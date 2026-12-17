import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile

base = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(base / "work/admin-build/tests"))
import test_drive as test
new_app = test.APP
test.APP = base / "outputs/local-drive/drive"
with tempfile.TemporaryDirectory(prefix="drive-upgrade-") as testdir:
    server = test.Server(Path(testdir))
    pw = secrets.token_urlsafe(24)
    subprocess.run([test.APP,"add-user","before"],input=pw,text=True,env=server.env,check=True,capture_output=True)
    try:
        server.start()
        old = test.Browser(server.origin)
        old.login('before',pw)
        data = os.urandom(32003)
        code, folder, _, _ = old.upload(old.root,'saved.bin',data,'Archive')
        assert code == 200
        link = old.page(folder).links['Download saved.bin']
        server.stop()
        test.APP = new_app
        server.start()
        new = test.Browser(server.origin)
        new.login('before',pw)
        assert new.root == old.root and new.request(link)[3] == data
        assert new.request('/admin')[0] == 403
        subprocess.run([test.APP,"grant-admin","before"],env=server.env,check=True,capture_output=True)
        assert new.request('/admin')[1] == '/login'
        assert new.request('/admin')[1] == '/login'
        fields = test.urlencode({"username":"before","password":pw,"_csrf":new.page('/login').csrf}).encode()
        code, path, _, page = new.request('/login', fields)
        assert code==200 and path=='/admin' and b'Admin dashboard' in page
        assert b'32003 bytes' in page
        assert new.request(link)[3] == data
        print('Upgrade passed: original account, password, folder and file bytes preserved. CLI permission change requires fresh login. Direct dashboard sign-in passed.')
    finally:
        server.stop()
