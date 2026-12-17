import sys
import tempfile
import subprocess
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent / "admin-build/tests"))
from test_drive import APP, Server, Browser

with tempfile.TemporaryDirectory(prefix="preview-localdrive-") as temp:
    server = Server(Path(temp))
    def run(*args, password=None):
        subprocess.run([str(APP), *args], env=server.env, input=password, check=True, text=True, capture_output=True)
    run("add-user", "studio", password="Preview-only-438610")
    run("grant-admin", "studio")
    try:
        server.start()
        browser = Browser(server.origin)
        browser.login("studio","Preview-only-438610")
        for name, limit in [("mira","256"), ("chris","1024")]:
            browser.submit("/admin/users", username=name, password="Disposable-only-438610", limit=limit)
        browser.submit("/admin/users/chris/status",active="false")
        print(server.origin + "/admin", flush=True)
        input()
    finally:
        server.stop()
