"""Local preview: the app on :8791 with the mock provider on :8792, using throwaway data in .dev."""
import os
import subprocess
import sys
from pathlib import Path

WEB = Path(__file__).resolve().parent.parent
env = {**os.environ, "DATA_DIR": str(WEB / ".dev/preview-data"), "TMPDIR": str(WEB / ".dev/tmp"),
       "PORT": "8791", "BIND": "127.0.0.1", "INSECURE_COOKIE": "1", "PYTHONDONTWRITEBYTECODE": "1",
       "PYTHONUNBUFFERED": "1"}
mock = subprocess.Popen([sys.executable, str(WEB / "tests/mock_provider.py"), "8792"], env=env)
try:
    subprocess.run([sys.executable, "-m", "openwave.app"], cwd=WEB, env=env)
finally:
    mock.terminate()
