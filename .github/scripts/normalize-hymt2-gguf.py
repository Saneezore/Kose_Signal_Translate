"""Update the tensor type IDs in the checksum-verified Tencent 1.25-bit GGUF."""

import struct
import sys


SCALAR_BYTES = {0: 1, 1: 1, 2: 2, 3: 2, 4: 4, 5: 4, 6: 4, 7: 1, 10: 8, 11: 8, 12: 8}


def normalize(path):
    with open(path, "r+b") as model:
        def read(fmt):
            return struct.unpack(fmt, model.read(struct.calcsize(fmt)))

        def skip_string():
            size, = read("<Q")
            model.seek(size, 1)

        def skip_value(kind, count=1):
            if kind == 8:
                for _ in range(count):
                    skip_string()
            elif kind == 9 and count == 1:
                entry_type, entries = read("<IQ")
                if entry_type == 9:
                    raise ValueError("Unexpected nested GGUF array")
                skip_value(entry_type, entries)
            else:
                model.seek(SCALAR_BYTES[kind] * count, 1)

        magic, version, tensors, fields = read("<4sIQQ")
        if (magic, version, tensors) != (b"GGUF", 3, 354):
            raise ValueError("Unexpected Hy-MT2 GGUF header")
        for _ in range(fields):
            skip_string()
            kind, = read("<I")
            skip_value(kind)

        old_type_positions = []
        for _ in range(tensors):
            skip_string()
            dimensions, = read("<I")
            model.seek(8 * dimensions, 1)
            position = model.tell()
            kind, _ = read("<IQ")
            if kind == 42:
                old_type_positions.append(position)

        if len(old_type_positions) != 224:
            raise ValueError("Unexpected Hy-MT2 tensor types")
        # Tencent's model predates the STQ1_0 enum move from 42 to 43.
        # The type IDs change. Tensor data and offsets are preserved.
        for position in old_type_positions:
            model.seek(position)
            model.write(struct.pack("<I", 43))


if __name__ == "__main__":
    normalize(sys.argv[1])
