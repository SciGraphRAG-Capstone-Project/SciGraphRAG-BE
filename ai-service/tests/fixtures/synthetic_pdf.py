"""Tiny license-free PDF fixtures generated without an additional parser dependency."""

from pathlib import Path


def write_scientific_pdf(path: Path, *, title: str = "Synthetic Scientific Paper") -> Path:
    content = """BT /F1 18 Tf 72 740 Td (Synthetic Scientific Paper) Tj ET
BT /F1 12 Tf 72 705 Td (Machine-readable experimental results.) Tj ET
0.8 w 72 610 360 72 re S
72 634 m 432 634 l S
192 610 m 192 682 l S
312 610 m 312 682 l S
BT /F1 10 Tf 82 658 Td (Method) Tj ET
BT /F1 10 Tf 202 658 Td (Dataset) Tj ET
BT /F1 10 Tf 322 658 Td (Score) Tj ET
BT /F1 10 Tf 82 620 Td (GraphRAG) Tj ET
BT /F1 10 Tf 202 620 Td (SyntheticSet) Tj ET
BT /F1 10 Tf 322 620 Td (0.91) Tj ET
BT /F1 12 Tf 72 560 Td (E = mc^2) Tj ET
""".encode("ascii")
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        _stream(content),
    ]
    path.write_bytes(_pdf(objects, title=title))
    return path


def write_image_only_pdf(path: Path) -> Path:
    image = b"00>"
    content = b"q 500 0 0 700 50 50 cm /Im1 Do Q\n"
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /XObject << /Im1 4 0 R >> >> /Contents 5 0 R >>",
        b"<< /Type /XObject /Subtype /Image /Width 1 /Height 1 "
        b"/ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /ASCIIHexDecode "
        + f"/Length {len(image)} >>\nstream\n".encode()
        + image
        + b"\nendstream",
        _stream(content),
    ]
    path.write_bytes(_pdf(objects))
    return path


def write_formula_pdf(path: Path) -> Path:
    content = (
        "BT /F1 12 Tf 72 730 Td "
        "(The closed-form solution is given by the following equation.) Tj ET\n"
        "BT /F1 20 Tf 155 610 Td (x = y +) Tj ET\n"
        "BT /F1 18 Tf 315 636 Td (a + b) Tj ET\n"
        "1.2 w 300 626 m 395 626 l S\n"
        "BT /F1 18 Tf 340 594 Td (c) Tj ET\n"
        "BT /F1 14 Tf 475 612 Td (\\(1\\)) Tj ET\n"
        "BT /F1 12 Tf 72 520 Td (where a, b, and c are scalar coefficients.) Tj ET\n"
    ).encode("ascii")
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>",
        _stream(content),
    ]
    path.write_bytes(_pdf(objects))
    return path


def _stream(content: bytes) -> bytes:
    return f"<< /Length {len(content)} >>\nstream\n".encode() + content + b"endstream"


def _pdf(objects: list[bytes], *, title: str | None = None) -> bytes:
    document_objects = list(objects)
    info_reference = ""
    if title is not None:
        escaped_title = title.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
        document_objects.append(f"<< /Title ({escaped_title}) >>".encode("ascii"))
        info_reference = f" /Info {len(document_objects)} 0 R"
    output = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = [0]
    for object_number, body in enumerate(document_objects, start=1):
        offsets.append(len(output))
        output.extend(f"{object_number} 0 obj\n".encode())
        output.extend(body)
        output.extend(b"\nendobj\n")
    xref_offset = len(output)
    output.extend(f"xref\n0 {len(document_objects) + 1}\n".encode())
    output.extend(b"0000000000 65535 f \n")
    for offset in offsets[1:]:
        output.extend(f"{offset:010d} 00000 n \n".encode())
    output.extend(
        f"trailer\n<< /Size {len(document_objects) + 1} /Root 1 0 R{info_reference} >>\n"
        f"startxref\n{xref_offset}\n%%EOF\n".encode()
    )
    return bytes(output)
