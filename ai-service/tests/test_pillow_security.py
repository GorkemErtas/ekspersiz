import subprocess
import sys
import unittest


class PillowSecurityTest(unittest.TestCase):
    def test_integer_image_math_handles_signed_overflow(self):
        # GHSA-rr9w-vmjp-9cg9 can terminate the interpreter. Isolate the native call.
        result = subprocess.run([sys.executable, "-c", """
from PIL import Image, ImageMath, features
assert all(features.check(codec) for codec in ("jpg", "webp", "zlib"))
a = Image.new("I", (1, 1), -(2**31))
b = Image.new("I", (1, 1), -1)
print(ImageMath.lambda_eval(lambda args: args["a"] / args["b"], a=a, b=b).getpixel((0, 0)))
print(ImageMath.lambda_eval(lambda args: args["a"] % args["b"], a=a, b=b).getpixel((0, 0)))
"""], capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), ["-2147483648", "0"])
