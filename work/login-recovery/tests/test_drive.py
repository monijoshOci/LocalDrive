"""End-to-end checks against the packaged app. Run with python3 tests/test_drive.py."""
import concurrent.futures
import http.client
import http.cookiejar
from html.parser import HTMLParser
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile
import time
import unittest
from urllib.error import HTTPError
from urllib.parse import urlencode, urlsplit
from urllib.request import build_opener, HTTPCookieProcessor, ProxyHandler, Request
import uuid

APP = Path(__file__).resolve().parents[1] / "drive"


class FolderPage(HTMLParser):
    def __init__(self, body):
        super().__init__()
        self.csrf = None
        self.links = {}
        self.anchor = None
        self.label = []
        self.feed(body.decode())

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "input" and attrs.get("name") == "_csrf":
            self.csrf = attrs["value"]
        if tag == "a":
            self.anchor = attrs["href"]
            self.label = []

    def handle_data(self, text):
        if self.anchor is not None:
            self.label.append(text)

    def handle_endtag(self, tag):
        if tag == "a" and self.anchor is not None:
            self.links[" ".join("".join(self.label).split())] = self.anchor
            self.anchor = None


class Browser:
    def __init__(self, origin):
        self.origin = origin
        self.cookies = http.cookiejar.CookieJar()
        self.opener = build_opener(ProxyHandler({}), HTTPCookieProcessor(self.cookies))

    def request(self, path, data=None, headers=None):
        request = Request(self.origin + path, data=data, headers=headers or {})
        try:
            response = self.opener.open(request, timeout=15)
        except HTTPError as e:
            response = e
        with response:
            return response.status, urlsplit(response.geturl()).path, response.headers, response.read()

    def page(self, path):
        code, _, _, body = self.request(path)
        if code != 200:
            raise AssertionError(f"GET {path}: {code}")
        return FolderPage(body)

    def login(self, username, password):
        token = self.page("/login").csrf
        data = urlencode({"username": username, "password": password, "_csrf": token}).encode()
        code, path, _, _ = self.request("/login", data)
        if code != 200 or not path.startswith("/folders/"):
            raise AssertionError(f"Login for {username}: {code} {path}")
        self.root = path

    def multipart(self, name, content, subfolder):
        boundary = uuid.uuid4().hex
        token = self.page(self.root).csrf
        lines = []
        for field, value in (("_csrf", token), ("subfolder", subfolder)):
            lines.extend([f"--{boundary}".encode(), f'Content-Disposition: form-data; name="{field}"'.encode(),
                          b"", value.encode()])
        lines.extend([f"--{boundary}".encode(), f'Content-Disposition: form-data; name="file"; filename="{name}"'.encode(),
                      b"Content-Type: application/octet-stream", b"", content, f"--{boundary}--".encode(), b""])
        return b"\r\n".join(lines), {"Content-Type": f"multipart/form-data; boundary={boundary}"}

    def upload(self, folder, name, content, subfolder=""):
        body, headers = self.multipart(name, content, subfolder)
        return self.request(folder + "/files", body, headers)


class Server:
    def __init__(self, data):
        self.data = data
        self.env = {**os.environ, "DRIVE_DATA_DIR": str(data)}
        self.process = None

    def start(self):
        log = self.data / "test-server.log"
        with log.open("wb") as stream:
            self.process = subprocess.Popen([str(APP), "--server.port=0"], env=self.env,
                                            stdout=stream, stderr=subprocess.STDOUT)
        for _ in range(200):
            output = log.read_text(errors="replace")
            port = re.search(r"Tomcat started on port (\d+)", output)
            if port:
                self.origin = "http://127.0.0.1:" + port.group(1)
                return
            if self.process.poll() is not None:
                break
            time.sleep(0.1)
        raise AssertionError(f"Server startup failed\n{output[-4000:]}")

    def stop(self):
        if self.process and self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()


class DriveTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = tempfile.TemporaryDirectory(prefix="local-drive-test-")
        cls.addClassCleanup(directory.cleanup)
        cls.server = Server(Path(directory.name))
        cls.addClassCleanup(cls.server.stop)
        cls.passwords = {}
        for username in ("alice", "bob"):
            password = secrets.token_urlsafe(24)
            subprocess.run([str(APP), "add-user", username], env=cls.server.env, input=password + "\n",
                           text=True, capture_output=True, check=True)
            cls.passwords[username] = password
        cls.server.start()

    def session(self, username):
        browser = Browser(self.server.origin)
        browser.login(username, self.passwords[username])
        return browser

    def test_private_upload_listing_download_and_restart(self):
        users = [self.session("alice"), self.session("bob")]
        contents = [b"Alice\x00" + os.urandom(16384), b"Bob\xff" + os.urandom(32768)]
        files, folders = [], []
        for index, browser in enumerate(users):
            code, nested, _, _ = browser.upload(browser.root, "report.bin", contents[index], "Receipts/2026")
            self.assertEqual(code, 200)
            root = browser.page(browser.root)
            receipts = root.links["Open folder Receipts"]
            self.assertNotIn("Download report.bin", root.links)
            self.assertEqual(browser.page(receipts).links["Open folder 2026"], nested)
            leaf = browser.page(nested)
            files.append(leaf.links["Download report.bin"])
            folders.append(nested)
            code, _, headers, body = browser.request(files[index])
            self.assertEqual((code, body), (200, contents[index]))
            self.assertIn("attachment", headers["Content-Disposition"])
            self.assertIn("report.bin", headers["Content-Disposition"])
        self.assertNotEqual(files[0], files[1])
        for index, browser in enumerate(users):
            other = 1 - index
            self.assertEqual(browser.request(users[other].root)[0], 404)
            self.assertEqual(browser.request(folders[other])[0], 404)
            self.assertEqual(browser.request(files[other])[0], 404)
            self.assertEqual(browser.upload(folders[other], "misplaced.txt", b"wrong owner")[0], 404)
            self.assertNotIn("Download misplaced.txt", users[other].page(folders[other]).links)
        self.server.stop()
        self.server.start()
        for index, username in enumerate(("alice", "bob")):
            browser = self.session(username)
            self.assertEqual(browser.page(folders[index]).links["Download report.bin"], files[index])
            self.assertEqual(browser.request(files[index])[3], contents[index])
            self.assertEqual(browser.request(files[1 - index])[0], 404)

    def test_duplicate_uploads_preserve_one_complete_copy(self):
        browsers = [self.session("alice"), self.session("alice")]
        contents = [b"first version", b"second version"]
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            jobs = [pool.submit(browser.upload, browser.root, "duplicate.txt", body, "Duplicates")
                    for browser, body in zip(browsers, contents)]
            results = [job.result() for job in jobs]
        self.assertEqual(sorted(result[0] for result in results), [200, 409])
        winner = next(i for i, result in enumerate(results) if result[0] == 200)
        path = browsers[winner].page(results[winner][1]).links["Download duplicate.txt"]
        self.assertEqual(browsers[winner].request(path)[3], contents[winner])

    def test_cancelled_upload_stays_out_of_directory(self):
        browser = self.session("bob")
        body, headers = browser.multipart("cancelled.bin", b"x" * 65536, "Interrupted")
        path = browser.root + "/files"
        request = Request(browser.origin + path)
        browser.cookies.add_cookie_header(request)
        headers.update({"Content-Length": str(len(body)), "Cookie": request.get_header("Cookie")})
        connection = http.client.HTTPConnection(urlsplit(browser.origin).netloc, timeout=5)
        connection.request("POST", path, body=body[:len(body) // 2], headers=headers)
        connection.close()
        # A subsequent completed transfer verifies the server still accepts requests.
        self.assertEqual(browser.upload(browser.root, "empty.bin", b"")[0], 200)
        page = browser.page(browser.root)
        self.assertNotIn("Open folder Interrupted", page.links)
        self.assertEqual(browser.request(page.links["Download empty.bin"])[3], b"")

    def test_sign_in_required_and_logout_ends_session(self):
        browser = self.session("alice")
        anonymous = Browser(self.server.origin)
        self.assertEqual(anonymous.request(browser.root)[1], "/login")
        token = browser.page(browser.root).csrf
        self.assertEqual(browser.request("/logout", urlencode({"_csrf": token}).encode())[1], "/login")
        self.assertEqual(browser.request(browser.root)[1], "/login")

    def test_open_login_form_recovers_after_server_restart(self):
        browser = Browser(self.server.origin)
        old_form = browser.page("/login")
        self.server.stop()
        self.server.start()
        browser.origin = self.server.origin

        fields = {"username": "alice", "password": self.passwords["alice"], "_csrf": old_form.csrf}
        code, path, _, body = browser.request("/login", urlencode(fields).encode())
        self.assertEqual((code, path), (200, "/login"))
        self.assertIn(b"Your sign-in form expired", body)
        self.assertEqual(browser.request("/")[1], "/login")
        fields["_csrf"] = FolderPage(body).csrf
        code, path, _, _ = browser.request("/login", urlencode(fields).encode())
        self.assertEqual(code, 200)
        self.assertTrue(path.startswith("/folders/"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
