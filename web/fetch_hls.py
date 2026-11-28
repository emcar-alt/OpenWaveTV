"""Build step: downloads the pinned hls.js release from npm and checks its published hash."""
import base64
import hashlib
import io
import sys
import tarfile
import urllib.request

VERSION = "1.7.4"
SHA512 = "3GlxGdPvT2YHvQYOt+yOzT/DEior/qJVNIylHA77kgeoBTdQQqi70GwefNEUmHQeNGyjC8U62+bruqW/Tpm+tg=="

data = urllib.request.urlopen(f"https://registry.npmjs.org/hls.js/-/hls.js-{VERSION}.tgz", timeout=120).read()
if base64.b64encode(hashlib.sha512(data).digest()).decode() != SHA512:
    sys.exit("hls.js checksum mismatch")
with tarfile.open(fileobj=io.BytesIO(data)) as archive:
    for member, name in (("package/dist/hls.min.js", "hls.min.js"), ("package/LICENSE", "hls.LICENSE.txt")):
        with open(f"{sys.argv[1]}/{name}", "wb") as out:
            out.write(archive.extractfile(member).read())
