"""Sample documents for the screenshots in the README: a brochure with a C2PA picture, a signed contract and a plain report."""
import io, os, sys
import pikepdf
from pikepdf import Name, Dictionary, String
from PIL import Image
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

F = sys.argv[1] if len(sys.argv) > 1 else "fixtures"
XMP = """<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Example XMP 1.0">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:xmp="http://ns.adobe.com/xap/1.0/"
    xmlns:pdf="http://ns.adobe.com/pdf/1.3/" xmlns:xmpMM="http://ns.adobe.com/xap/1.0/mm/"
    xmp:CreatorTool="Example Layout 12" xmp:CreateDate="2026-11-20T10:15:00+01:00" xmp:ModifyDate="2026-12-01T08:00:00+01:00"
    pdf:Producer="Example PDF Library 4.2" xmpMM:DocumentID="uuid:6f1d2c4e-1111-4a5b-9c1d-123456789abc">
   <dc:title><rdf:Alt><rdf:li xml:lang="x-default">%s</rdf:li></rdf:Alt></dc:title>
   <dc:creator><rdf:Seq><rdf:li>Alex Example</rdf:li></rdf:Seq></dc:creator>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""


def make(name, title, pages, picture=None):
    buf = io.BytesIO()
    c = canvas.Canvas(buf, pagesize=A4)
    c.setTitle(title); c.setAuthor("Alex Example"); c.setCreator("Example Layout 12"); c.setProducer("Example PDF Library 4.2"); c.setKeywords("example; sample")
    for i in range(pages):
        c.setFont("Helvetica-Bold", 20); c.drawString(72, 760, title)
        c.setFont("Helvetica", 11)
        for k in range(12): c.drawString(72, 720 - 18 * k, "Sample text of page %d, line %d. This document is made up." % (i + 1, k + 1))
        c.showPage()
    c.save()
    pdf = pikepdf.open(io.BytesIO(buf.getvalue()))
    pdf.docinfo["/CreationDate"] = "D:20261120101500+01'00'"
    pdf.docinfo["/ModDate"] = "D:20261201080000+01'00'"
    pdf.Root.Lang = String("en-GB")
    pdf.Root.Metadata = pdf.make_stream((XMP % title).encode("utf-8"), Type=Name.Metadata, Subtype=Name.XML)
    if picture:
        w, h = Image.open(io.BytesIO(picture)).size
        img = pdf.make_stream(picture, Type=Name.XObject, Subtype=Name.Image, Width=w, Height=h, ColorSpace=Name.DeviceRGB, BitsPerComponent=8, Filter=Name.DCTDecode)
        page = pdf.pages[0]
        page.obj.Resources.XObject = Dictionary(Im1=img)
        page.contents_add(pdf.make_stream(b"q 451 0 0 338 72 140 cm /Im1 Do Q"))
    pdf.save(f"{F}/{name}.pdf")


make("sample_photo", "Island Guide", 12, open(F + "/c2pa_first.jpg", "rb").read())
make("sample_contract_unsigned", "Lease Agreement", 5)
make("sample_report", "Annual Report", 28)

import importlib.util
sys.argv = [sys.argv[0], F]
spec = importlib.util.spec_from_file_location("gen_signed", os.path.join(os.path.dirname(os.path.abspath(__file__)), "gen_signed.py"))
g = importlib.util.module_from_spec(spec); spec.loader.exec_module(g)
g.sign(F + "/sample_contract_unsigned.pdf", F + "/sample_contract.pdf", g.PdfSignatureMetadata(field_name="Signature1", md_algorithm="sha256",
    subfilter=g.fields.SigSeedSubFilter.PADES, reason="I agree to the terms", location="Exampletown", certify=True, docmdp_permissions=g.MDPPerm.FILL_FORMS,
    embed_validation_info=True, validation_context=g.vc(), use_pades_lta=True), ts=g.tsr, field_spec=g.SigFieldSpec("Signature1", on_page=4, box=(320, 40, 560, 120)))
os.remove(F + "/sample_contract_unsigned.pdf")
