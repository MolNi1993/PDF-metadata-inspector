"""C2PA fixtures: signed JPEG embedded in a PDF, and (if supported) a C2PA-signed PDF."""
import io, json, os, sys
import c2pa
import pikepdf
from pikepdf import Name, Dictionary, Array, String

F = sys.argv[1] if len(sys.argv) > 1 else "/tmp/fixtures"
CERTS = sys.argv[2] if len(sys.argv) > 2 else "/tmp/c2pa-rs/sdk/tests/fixtures/certs"
chain = open(f"{CERTS}/es256.pub", "rb").read()
key = open(f"{CERTS}/es256.pem", "rb").read()
info = c2pa.C2paSignerInfo(alg=b"es256", sign_cert=chain, private_key=key, ta_url=None)
signer = c2pa.Signer.from_info(info)

manifest = {
    "claim_generator_info": [{"name": "PDF-inspector-test-generator", "version": "0.1"}],
    "title": "KI-Testbild",
    "assertions": [
        {"label": "c2pa.actions.v2", "data": {"actions": [
            {"action": "c2pa.created", "when": "2026-11-30T12:00:00Z",
             "digitalSourceType": "http://cv.iptc.org/newscodes/digitalsourcetype/trainedAlgorithmicMedia",
             "softwareAgent": {"name": "Imaginator AI", "version": "3.1"},
             "description": "Bild durch KI erzeugt",
             "parameters": {"com.example.ai_model": "imaginator-xl", "com.example.model_version": "2026-10",
                            "com.example.provider": "Example AI GmbH", "com.example.prompt": "Ein blaues Testmuster mit weißen Linien"}},
            {"action": "c2pa.edited", "when": "2026-11-30T12:05:00Z", "softwareAgent": {"name": "Photoshop", "version": "26.1"},
             "digitalSourceType": "http://cv.iptc.org/newscodes/digitalsourcetype/compositeWithTrainedAlgorithmicMedia"}]}},
        {"label": "stds.schema-org.CreativeWork", "data": {"@context": "https://schema.org", "@type": "CreativeWork",
            "author": [{"@type": "Person", "name": "Erika Fotografin"}]}},
    ],
}

def sign(src_bytes, fmt, manifest_def, ingredient=None):
    b = c2pa.Builder(json.dumps(manifest_def))
    if ingredient is not None:
        b.add_ingredient(json.dumps({"title": ingredient[0], "relationship": "parentOf", "label": "ingredient_1"}), ingredient[1], io.BytesIO(ingredient[2]))
    out = io.BytesIO()
    b.sign(signer, fmt, io.BytesIO(src_bytes), out)
    return out.getvalue()

src = open(F + "/exif_test.jpg", "rb").read()
first = sign(src, "image/jpeg", manifest)
open(F + "/c2pa_first.jpg", "wb").write(first)
# second generation with an ingredient → manifest store with 2 manifests
m2 = dict(manifest, title="KI-Testbild (bearbeitet)", assertions=[{"label": "c2pa.actions.v2", "data": {"actions": [
    {"action": "c2pa.opened", "when": "2026-12-01T09:00:00Z", "softwareAgent": {"name": "Editor X", "version": "9"}, "parameters": {"ingredientIds": ["ingredient_1"]}},
    {"action": "c2pa.color_adjustments", "when": "2026-12-01T09:01:00Z", "softwareAgent": {"name": "Editor X", "version": "9"}}]}}])
second = sign(first, "image/jpeg", m2, ingredient=("KI-Testbild", "image/jpeg", first))
open(F + "/c2pa_image.jpg", "wb").write(second)
r = c2pa.Reader("image/jpeg", io.BytesIO(second))
print("reader:", json.loads(r.json()).get("validation_state"), list(json.loads(r.json())["manifests"].keys())[:3])

# PDF containing the signed JPEG as an unchanged DCTDecode image
pdf = pikepdf.open(F + "/noinfo.pdf")
from PIL import Image
w, h = Image.open(io.BytesIO(second)).size
img = pdf.make_stream(second, Type=Name.XObject, Subtype=Name.Image, Width=w, Height=h, ColorSpace=Name.DeviceRGB, BitsPerComponent=8, Filter=Name.DCTDecode)
pg = pdf.pages[0]
pg.obj.Resources = Dictionary(XObject=Dictionary(C2=img))
pg.contents_add(pdf.make_stream(b"q 320 0 0 240 72 400 cm /C2 Do Q"))
pdf.docinfo["/Title"] = "PDF mit C2PA-Bild"
pdf.save(F + "/c2pa_image.pdf")

# C2PA-signed PDF (document level, /AF C2PA_Manifest)
try:
    doc_manifest = dict(manifest, title="C2PA-PDF", assertions=[{"label": "c2pa.actions.v2", "data": {"actions": [
        {"action": "c2pa.created", "when": "2026-12-02T10:00:00Z", "softwareAgent": {"name": "PDF Studio Test", "version": "1.0"},
         "digitalSourceType": "http://cv.iptc.org/newscodes/digitalsourcetype/digitalCreation"}]}}])
    signed_pdf = sign(open(F + "/meta_full.pdf", "rb").read(), "application/pdf", doc_manifest)
    open(F + "/c2pa_doc.pdf", "wb").write(signed_pdf)
    r = c2pa.Reader("application/pdf", io.BytesIO(signed_pdf))
    print("pdf reader:", json.loads(r.json()).get("validation_state"), json.loads(r.json()).get("validation_status"))
except Exception as e:
    print("PDF signing not supported:", e)
