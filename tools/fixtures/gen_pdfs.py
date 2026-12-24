"""Base PDF fixtures with rich metadata for PDF inspector tests."""
import io, os, sys, subprocess
import pikepdf
from pikepdf import Name, Dictionary, Array, String
from reportlab.pdfgen import canvas
from reportlab.lib.pagesizes import A4, A3, letter, landscape
from PIL import Image
import piexif

OUT = sys.argv[1] if len(sys.argv) > 1 else "fixtures"
os.makedirs(OUT, exist_ok=True)

def jpeg_with_metadata(w=640, h=480, color=(30, 120, 200)):
    img = Image.new("RGB", (w, h), color)
    for x in range(0, w, 40):
        for y in range(h): img.putpixel((x, y), (255, 255, 255))
    exif = {
        "0th": {piexif.ImageIFD.Artist: b"Alex Example", piexif.ImageIFD.Copyright: b"(c) 2026 Alex Example",
                piexif.ImageIFD.Make: b"Canon", piexif.ImageIFD.Model: b"Canon EOS R5", piexif.ImageIFD.Software: b"Adobe Photoshop 26.1 (Windows)",
                piexif.ImageIFD.DateTime: b"2026:11:30 14:22:05", piexif.ImageIFD.ImageDescription: b"Test picture with EXIF",
                piexif.ImageIFD.Orientation: 1, piexif.ImageIFD.XPAuthor: "Alex (Windows)".encode("utf-16le"),
                piexif.ImageIFD.XPTitle: "Windows title".encode("utf-16le"), piexif.ImageIFD.XPComment: "Windows comment".encode("utf-16le"),
                piexif.ImageIFD.XPKeywords: "Test;PDF;EXIF".encode("utf-16le"), piexif.ImageIFD.XPSubject: "Windows subject".encode("utf-16le")},
        "Exif": {piexif.ExifIFD.DateTimeOriginal: b"2026:11:28 09:15:30", piexif.ExifIFD.DateTimeDigitized: b"2026:11:28 09:15:31",
                 piexif.ExifIFD.OffsetTime: b"+01:00", piexif.ExifIFD.OffsetTimeOriginal: b"+01:00", piexif.ExifIFD.OffsetTimeDigitized: b"+01:00",
                 piexif.ExifIFD.BodySerialNumber: b"025021000123", piexif.ExifIFD.LensMake: b"Canon", piexif.ExifIFD.LensModel: b"RF24-105mm F4 L IS USM",
                 piexif.ExifIFD.LensSerialNumber: b"9876543210", piexif.ExifIFD.CameraOwnerName: b"Alex Example", piexif.ExifIFD.ImageUniqueID: b"A1B2C3D4E5F60718293A4B5C6D7E8F90",
                 piexif.ExifIFD.ExifVersion: b"0232", piexif.ExifIFD.PixelXDimension: w, piexif.ExifIFD.PixelYDimension: h, piexif.ExifIFD.ColorSpace: 1,
                 piexif.ExifIFD.ISOSpeedRatings: 400, piexif.ExifIFD.ExposureTime: (1, 250), piexif.ExifIFD.FNumber: (56, 10), piexif.ExifIFD.FocalLength: (50, 1),
                 piexif.ExifIFD.Flash: 16, piexif.ExifIFD.WhiteBalance: 0, piexif.ExifIFD.ExposureMode: 0,
                 piexif.ExifIFD.UserComment: b"ASCII\x00\x00\x00Comment in the picture", piexif.ExifIFD.MakerNote: b"CANON\x00" + bytes(range(40))},
        "GPS": {piexif.GPSIFD.GPSLatitudeRef: b"N", piexif.GPSIFD.GPSLatitude: ((0, 1), (0, 1), (0, 1)), piexif.GPSIFD.GPSLongitudeRef: b"E",
                piexif.GPSIFD.GPSLongitude: ((0, 1), (0, 1), (0, 1))},
        "1st": {}, "thumbnail": None,
    }
    th = Image.new("RGB", (80, 60), color); tb = io.BytesIO(); th.save(tb, "JPEG"); exif["thumbnail"] = tb.getvalue()
    exif["1st"] = {piexif.ImageIFD.Compression: 6}
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=85, exif=piexif.dump(exif), icc_profile=None)
    data = buf.getvalue()
    # add XMP (APP1), IPTC (APP13) and a COM segment after SOI/APP0
    xmp = (b'http://ns.adobe.com/xap/1.0/\x00<?xpacket begin="\xef\xbb\xbf" id="W5M0MpCehiHzreSzNTczkc9d"?><x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
           b'<rdf:Description rdf:about="" xmlns:photoshop="http://ns.adobe.com/photoshop/1.0/" xmlns:Iptc4xmpExt="http://iptc.org/std/Iptc4xmpExt/2008-02-29/" photoshop:Credit="Example Agency" '
           b'Iptc4xmpExt:DigitalSourceType="http://cv.iptc.org/newscodes/digitalsourcetype/digitalCapture"/></rdf:RDF></x:xmpmeta><?xpacket end="w"?>')
    app1 = b"\xff\xe1" + (len(xmp) + 2).to_bytes(2, "big") + xmp
    iptc_rec = b"\x1c\x02\x50" + len(b"Alex IPTC").to_bytes(2, "big") + b"Alex IPTC" + b"\x1c\x02\x74" + len(b"IPTC Copyright").to_bytes(2, "big") + b"IPTC Copyright"
    irb = b"8BIM\x04\x04\x00\x00" + len(iptc_rec).to_bytes(4, "big") + iptc_rec + (b"\x00" if len(iptc_rec) % 2 else b"")
    app13 = b"\xff\xed" + (len(irb) + 16).to_bytes(2, "big") + b"Photoshop 3.0\x00" + irb
    com = b"\xff\xfe" + (len(b"JPEG comment") + 2).to_bytes(2, "big") + b"JPEG comment"
    # insert after SOI + APP0 (if present) + Exif APP1
    p = 2
    while data[p] == 0xFF and data[p + 1] in (0xE0, 0xE1):
        p += 2 + int.from_bytes(data[p + 2:p + 4], "big")
    return data[:p] + app1 + app13 + com + data[p:]

XMP_FULL = """<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 9.1-c002 test">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:dc="http://purl.org/dc/elements/1.1/"
    xmlns:xmp="http://ns.adobe.com/xap/1.0/"
    xmlns:xmpMM="http://ns.adobe.com/xap/1.0/mm/"
    xmlns:stEvt="http://ns.adobe.com/xap/1.0/sType/ResourceEvent#"
    xmlns:stRef="http://ns.adobe.com/xap/1.0/sType/ResourceRef#"
    xmlns:xmpRights="http://ns.adobe.com/xap/1.0/rights/"
    xmlns:pdf="http://ns.adobe.com/pdf/1.3/"
    xmlns:pdfx="http://ns.adobe.com/pdfx/1.3/"
    xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/"
    xmlns:pdfuaid="http://www.aiim.org/pdfua/ns/id/"
    xmlns:photoshop="http://ns.adobe.com/photoshop/1.0/"
    xmlns:Iptc4xmpCore="http://iptc.org/std/Iptc4xmpCore/1.0/xmlns/"
    xmlns:Iptc4xmpExt="http://iptc.org/std/Iptc4xmpExt/2008-02-29/"
    xmlns:dcterms="http://purl.org/dc/terms/"
    xmlns:acme="http://ns.acme.example/secret/1.0/"
    xmp:CreatorTool="Microsoft Word for Microsoft 365"
    xmp:CreateDate="2026-11-20T10:15:00+01:00"
    xmp:ModifyDate="2026-12-01T08:00:00+01:00"
    xmp:MetadataDate="2026-12-01T08:00:00+01:00"
    xmpMM:DocumentID="uuid:6f1d2c4e-0000-4a5b-9c1d-123456789abc"
    xmpMM:InstanceID="uuid:aa11bb22-cc33-dd44-ee55-ff6677889900"
    xmpMM:OriginalDocumentID="xmp.did:1234ABCD"
    xmpRights:Marked="True"
    xmpRights:WebStatement="https://example.test/rights"
    pdf:Producer="Microsoft® Word for Microsoft 365"
    pdf:Keywords="Test; metadata; XMP"
    pdfx:Department="Inspection"
    pdfx:SourceModified="D:20261120091500"
    pdfaid:part="2" pdfaid:conformance="B"
    pdfuaid:part="1"
    photoshop:AuthorsPosition="Analyst"
    Iptc4xmpExt:DigitalSourceType="http://cv.iptc.org/newscodes/digitalsourcetype/compositeWithTrainedAlgorithmicMedia"
    dcterms:provenance="https://cai-manifests.example.test/manifests/urn:uuid:1234"
    acme:ProjectCode="X-42" acme:Secret="yes">
   <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Test document (XMP)</rdf:li><rdf:li xml:lang="fr-FR">Document de test</rdf:li></rdf:Alt></dc:title>
   <dc:creator><rdf:Seq><rdf:li>Alex Example</rdf:li></rdf:Seq></dc:creator>
   <dc:description><rdf:Alt><rdf:li xml:lang="x-default">Example papers</rdf:li></rdf:Alt></dc:description>
   <dc:rights><rdf:Alt><rdf:li xml:lang="x-default">© 2026 Alex Example</rdf:li></rdf:Alt></dc:rights>
   <dc:language><rdf:Bag><rdf:li>de-DE</rdf:li></rdf:Bag></dc:language>
   <xmpRights:UsageTerms><rdf:Alt><rdf:li xml:lang="x-default">For testing only</rdf:li></rdf:Alt></xmpRights:UsageTerms>
   <Iptc4xmpCore:CreatorContactInfo rdf:parseType="Resource"><Iptc4xmpCore:CiEmailWork>author@example.test</Iptc4xmpCore:CiEmailWork></Iptc4xmpCore:CreatorContactInfo>
   <xmpMM:DerivedFrom rdf:parseType="Resource"><stRef:instanceID>xmp.iid:0001</stRef:instanceID><stRef:documentID>xmp.did:0001</stRef:documentID><stRef:originalDocumentID>xmp.did:1234ABCD</stRef:originalDocumentID></xmpMM:DerivedFrom>
   <xmpMM:History><rdf:Seq>
     <rdf:li rdf:parseType="Resource"><stEvt:action>created</stEvt:action><stEvt:instanceID>xmp.iid:0001</stEvt:instanceID><stEvt:when>2026-11-20T10:15:00+01:00</stEvt:when><stEvt:softwareAgent>Adobe InDesign 20.0 (Windows)</stEvt:softwareAgent></rdf:li>
     <rdf:li rdf:parseType="Resource"><stEvt:action>converted</stEvt:action><stEvt:parameters>from application/x-indesign to application/pdf</stEvt:parameters><stEvt:softwareAgent>Adobe PDF Library 18.0</stEvt:softwareAgent><stEvt:changed>/</stEvt:changed><stEvt:when>2026-11-20T10:20:00+01:00</stEvt:when></rdf:li>
   </rdf:Seq></xmpMM:History>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""

IMG_XMP = """<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?><x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" xmlns:xmpMM="http://ns.adobe.com/xap/1.0/mm/" xmlns:tiff="http://ns.adobe.com/tiff/1.0/" xmlns:exif="http://ns.adobe.com/exif/1.0/" xmpMM:DocumentID="xmp.did:IMG-77" tiff:Make="Canon" exif:DateTimeOriginal="2026-11-28T09:15:30+01:00"/></rdf:RDF></x:xmpmeta><?xpacket end="r"?>"""

def base_pdf(path, pages, producer=None, invisible_text=False, image_page=False):
    c = canvas.Canvas(path, pagesize=A4)
    c.setTitle("Test document"); c.setAuthor("Alex Example"); c.setSubject("Example papers"); c.setKeywords("Test; metadata")
    c.setCreator("Microsoft Word for Microsoft 365"); c.setProducer(producer or "Microsoft® Word for Microsoft 365")
    for i, (size, txt) in enumerate(pages):
        c.setPageSize(size)
        if invisible_text:
            t = c.beginText(72, size[1] - 100); t.setTextRenderMode(3); t.setFont("Helvetica", 12)
            t.textLine("Invisible OCR text page %d — invoice no. 4711" % (i + 1)); c.drawText(t)
        else:
            c.setFont("Helvetica", 14); c.drawString(72, size[1] - 100, txt)
        c.showPage()
    c.save()

def add_image(pdf, page, jpeg, w, h, rect, metadata_xml=None):
    img = pdf.make_stream(jpeg, Type=Name.XObject, Subtype=Name.Image, Width=w, Height=h, ColorSpace=Name.DeviceRGB, BitsPerComponent=8, Filter=Name.DCTDecode)
    if metadata_xml:
        img.Metadata = pdf.make_stream(metadata_xml.encode("utf-8"), Type=Name.Metadata, Subtype=Name.XML)
    res = page.obj.get("/Resources") or Dictionary()
    page.obj.Resources = res
    if "/XObject" not in res: res.XObject = Dictionary()
    n = "/Im%d" % (len(res.XObject) + 1)
    res.XObject[n] = img
    x, y, dw, dh = rect
    page.contents_add(pdf.make_stream(f"q {dw} 0 0 {dh} {x} {y} cm {n} Do Q".encode()), prepend=False)
    return img

# ---------------------------------------------------------------- meta_full.pdf
tmp = OUT + "/_base.pdf"
base_pdf(tmp, [(A4, "Page 1 A4 portrait"), (landscape(letter), "Page 2 letter landscape"), (A3, "Page 3 A3"), ((400, 300), "Page 4 custom size")])
pdf = pikepdf.open(tmp)
pdf.docinfo["/CreationDate"] = "D:20261120101500+01'00'"
pdf.docinfo["/ModDate"] = "D:20261201080000+01'00'"
pdf.docinfo["/Trapped"] = Name("/False")
pdf.docinfo["/Department"] = "Société Exemple"
pdf.docinfo["/SourceModified"] = "D:20261120091500"
pdf.docinfo["/Company"] = "ACME Corp."
pdf.docinfo["/Unicode"] = String("Ünïcödé ✓ 中文")
pdf.Root.Lang = String("de-DE")
pdf.Root.MarkInfo = Dictionary(Marked=True)
pdf.Root.PieceInfo = Dictionary(Illustrator=Dictionary(LastModified=String("D:20261120101500"), Private=Dictionary(Data=String("secret"))))
pdf.Root.Metadata = pdf.make_stream(XMP_FULL.encode("utf-8"), Type=Name.Metadata, Subtype=Name.XML)
pdf.pages[1].Rotate = 90
pdf.pages[0].obj.Metadata = pdf.make_stream(IMG_XMP.replace("IMG-77", "PAGE-1").encode(), Type=Name.Metadata, Subtype=Name.XML)
jp = jpeg_with_metadata()
open(OUT + "/exif_test.jpg", "wb").write(jp)
add_image(pdf, pdf.pages[0], jp, 640, 480, (72, 300, 320, 240), IMG_XMP)
add_image(pdf, pdf.pages[2], jp, 640, 480, (72, 300, 320, 240))
plain = Image.new("L", (100, 100), 128).tobytes()
im2 = pdf.make_stream(plain, Type=Name.XObject, Subtype=Name.Image, Width=100, Height=100, ColorSpace=Name.DeviceGray, BitsPerComponent=8)
pdf.pages[3].obj.Resources = Dictionary(XObject=Dictionary(Gray=im2))
pdf.pages[3].contents_add(pdf.make_stream(b"q 100 0 0 100 50 50 cm /Gray Do Q"))
# attachments
att = pikepdf.AttachedFileSpec(pdf, b"Hello attachment", description="Note", filename="note.txt", mime_type="text/plain")
pdf.attachments["note.txt"] = att
annot = pdf.make_indirect(Dictionary(Type=Name.Annot, Subtype=Name.FileAttachment, Rect=[400, 700, 420, 720], Contents=String("Attachment"),
    FS=pikepdf.AttachedFileSpec(pdf, b"ANNOT-FILE", filename="annot.bin", mime_type="application/octet-stream").obj))
pdf.pages[0].Annots = pdf.make_indirect(Array([annot]))
pdf.save(OUT + "/meta_full.pdf")
os.remove(tmp)

# ---------------------------------------------------------------- ocr.pdf (scan + invisible text)
base_pdf(tmp, [(A4, ""), (A4, "")], producer="Tesseract 5.3.0 / OCRmyPDF 16.0", invisible_text=True)
pdf = pikepdf.open(tmp)
scan = Image.new("RGB", (1240, 1754), (250, 250, 245)); sb = io.BytesIO(); scan.save(sb, "JPEG", quality=60)
for p in pdf.pages: add_image(pdf, p, sb.getvalue(), 1240, 1754, (0, 0, 595.28, 841.89))
pdf.save(OUT + "/ocr.pdf"); os.remove(tmp)

# ---------------------------------------------------------------- noinfo.pdf (no Info, no XMP)
pdf = pikepdf.new(); pdf.add_blank_page(page_size=(595.28, 841.89))
if "/Info" in pdf.trailer: del pdf.trailer["/Info"]
pdf.save(OUT + "/noinfo.pdf", static_id=True)

# ---------------------------------------------------------------- encrypted
src = pikepdf.open(OUT + "/meta_full.pdf")
src.save(OUT + "/enc_owner.pdf", encryption=pikepdf.Encryption(owner="owner", user="", R=6, allow=pikepdf.Permissions(extract=False, modify_other=False)))
src.save(OUT + "/enc_user.pdf", encryption=pikepdf.Encryption(owner="owner", user="secret", R=4))
subprocess.run(["qpdf", "--linearize", OUT + "/meta_full.pdf", OUT + "/linearized.pdf"], check=True)
subprocess.run(["qpdf", "--object-streams=generate", OUT + "/meta_full.pdf", OUT + "/object_streams.pdf"], check=True)
print("written:", sorted(os.listdir(OUT)))
