# One-off corrections for the Azure captions (wrong drug and food names, broken numbers, long lines).
# Run ONCE after a fresh "make_video_captions_azure.py transcribe" (running it twice repeats some fixes):
#   python3 tools/fix_caption_text.py app/src/main/assets/education

import json, re, sys
D = sys.argv[1]
EN = {
 "01": [("see you in next video", "see you in the next video")],
 "02": [("a poor appetite, feeling full", "A poor appetite, feeling full"), ("blame these signs as wind", "blame these signs on wind"), ("lose a fan", "use a fan")],
 "03": [("your body cannot hold on to extra fluid", "your body can hold on to extra fluid"), ("taking extra water pill", "taking an extra water pill")],
 "05": [("NT-Pro BNP", "NT-proBNP")],
 "06": [("so much kwa on", "so much kuah on"), ("Suku Suku Saparo plate", "Suku-suku Separuh plate"), ("their salt is hidden", "Their salt is hidden")],
 "07": [("tetarik", "teh tarik")],
 "09": [("when their weight increase.", "when their weight increases."), ("taught you otherwise, call", "taught you. Otherwise, call"), ("to remember.", "Three things to remember.")],
 "10": [("enalipril", "enalapril"), ("methenamic acid", "mefenamic acid")],
 "11": [("aplurinone", "eplerenone"), ("jardiance or fortiga", "Jardiance or Forxiga"),
        ("Beta-blockers never stop suddenly MRAs potassium SGLT2 inhibitors care when you pass urine.", "Beta-blockers: never stop suddenly. MRAs: watch your potassium. SGLT2 inhibitors: take care when you pass urine.")],
 "12": [("ponstin", "Ponstan")],
 "14": [("Quitting smoking at any time,", "You can quit smoking at any time,"), ("the Mamic stall", "the mamak stall"), ("such as a wok or", "such as a walk or"), ("Rokok Don or Shisha", "rokok daun or shisha")],
 "15": [("Blood pressure first High", "Blood pressure first. High"), ("Food Matters Cut down", "Food matters. Cut down"), ("santhan", "santan"),
        ("Roti chanai, nasi lama, and char kwetiyo", "Roti canai, nasi lemak, and char kuey teow")],
 "16": [("known as hypoglycemic,", "known as hypoglycemia,"), ("Suku Suku Saparu plate", "Suku-suku Separuh plate"), ("tehtarek, popi,", "teh tarik, kopi,"), ("Now your kidneys Heart", "Now your kidneys. Heart")],
}
MS = {
 "01": [("jemput anda dalam video", "jumpa anda dalam video")],
 "03": [("mengajak anda satu pelan", "mengajar anda satu pelan"), ("mengehatkan", "mengehadkan")],
 "04": [("tentang Klan ini", "tentang pelan ini"), ("Hubungi 9, 9 9 atau 1 1 2", "Hubungi 999 atau 112"), ("dan 9 9 9 pada kad", "dan 999 pada kad"),
        ("merah hubungi 9 9 9 9 terima kasih", "merah, hubungi 999. Terima kasih"), ("Jabatan kecemasan", "jabatan kecemasan")],
 "05": [("seperti anti pro,", "seperti NT-pro")],
 "06": [("cubstork", "kiub stok"), ("lautnya", "lauknya"), ("cicap", "kicap"), ("petty burger", "patty burger"), ("digerai", "di gerai")],
 "07": [("Dak muka atau bibir anda dengan tuala basah?", "Tekap muka atau bibir anda dengan tuala basah.")],
 "09": [("lesix", "Lasix"), ("jangan langkah pil air", "jangan langkau pil air")],
 "10": [("ace inhibitus arbis dan armi", "perencat ACE, ARB dan ARNI"), ("enapril", "enalapril"), ("saku bitril", "sacubitril"), ("ace inhibitors boleh", "perencat ACE boleh"),
        ("kepada ARV", "kepada ARB"), ("ase inhibitor", "perencat ACE"), ("saku bitriel valsartan", "sacubitril valsartan"), ("30 6.00", "36 jam"),
        ("iboprofein diiclofenx", "ibuprofen, diclofenac"), ("mafinamik asid", "asid mefenamik")],
 "11": [("Betablokkers Mr A dan sglt two inhibitors", "Penyekat beta, MRA dan perencat SGLT2."), ("betablokkers seperti visoprolol atau methoprolol", "penyekat beta seperti bisoprolol atau metoprolol"),
        ("hubungi kini anda", "hubungi klinik anda"), ("beta blokcker", "penyekat beta"), ("berdegap", "berdegup"), ("mra iaitu spironlecton dan applerenon", "MRA iaitu spironolactone dan eplerenone"),
        ("perencat slt two", "perencat SGLT2"), ("emphagliflozine atau dapagiflozine", "empagliflozin atau dapagliflozin"), ("giadians atau forceiga", "Jardiance atau Forxiga"),
        ("beta bloker", "penyekat beta"), ("mra jangan ambil kelium", "MRA jangan ambil kalium"), ("sglt two", "SGLT2")],
 "12": [("ibu profen deklofenat mefenamik asid ponstan", "ibuprofen, diclofenac, asid mefenamik, Ponstan"), ("mengurukkan", "memburukkan"), ("explin", "aspirin"),
        ("Parasitamol", "parasetamol"), ("dekong gestan", "dekongestan"), ("entesid", "antasid"), ("aiurveda", "Ayurveda"), ("fitamin", "vitamin"), ("jadikah ini", "jadikan ini"), ("ambil anseks", "ambil NSAID")],
 "13": [("Tai chi dan chi Gong", "Tai Chi dan Qigong"), ("terlalu Lama", "terlalu lama")],
 "14": [("shisya", "shisha"), ("Kerajaan", "kerajaan"), ("bahan API", "bahan api"), ("putus ASA", "putus asa")],
 "15": [("santan ghii", "santan, minyak sapi"), ("cha kuetiau", "char kuey teow")],
 "16": [("hba satu C", "HbA1c"), ("darah gula", "gula darah"), ("hipoglisemik", "hipoglisemia"), ("bau, manisan", "Bawa manisan"), ("perencat sglt itu", "perencat SGLT2"), ("darah egfr", "darah eGFR")],
}
ALLCAPS = {"IA": "ia", "APA": "apa", "ITU": "itu", "PIL": "pil"}
LIMIT = {"en": 120, "ms": 110}

def split_long(cap, limit):
    text = cap["text"]
    if len(text) <= limit:
        return [cap]
    k = -(-len(text) // limit)
    # word start positions; cut at the space nearest each even point
    spaces = [m.start() for m in re.finditer(" ", text)]
    cuts = []
    for part in range(1, k):
        goal = len(text) * part / k
        best = min((s for s in spaces if not cuts or s > cuts[-1] + 20), key=lambda s: abs(s - goal), default=None)
        if best is not None: cuts.append(best)
    pieces, last = [], 0
    for c in cuts:
        pieces.append(text[last:c].strip()); last = c
    pieces.append(text[last:].strip())
    total = sum(len(p) for p in pieces)
    out, t = [], cap["start"]
    for i, p in enumerate(pieces):
        end = cap["end"] if i == len(pieces) - 1 else t + round((cap["end"] - cap["start"]) * len(p) / total)
        out.append({"start": t, "end": end, "text": p}); t = end
    return out

missing = []
for lang, table in (("en", EN), ("ms", MS)):
    for n in [f"{i:02d}" for i in range(1, 17)]:
        path = f"{D}/edu_{n}_{lang}.json"
        caps = json.load(open(path, encoding="utf-8"))
        for old, new in table.get(n, []):
            hits = sum(c["text"].count(old) for c in caps)
            if not hits: missing.append((n, lang, old))
            for c in caps: c["text"] = c["text"].replace(old, new)
        if lang == "ms":
            for c in caps:
                for k, v in ALLCAPS.items():
                    c["text"] = re.sub(rf"\b{k}\b", v, c["text"])

        fixed = []
        for i, c in enumerate(caps):  # keep captions in order without overlaps
            if fixed and c["start"] < fixed[-1]["end"]: c["start"] = fixed[-1]["end"]
            fixed.extend(split_long(c, LIMIT[lang]))
        caps = fixed
        for i, c in enumerate(caps):  # capital letter only where a new sentence starts
            if i == 0 or caps[i - 1]["text"].rstrip().endswith((".", "?", "!")):
                c["text"] = c["text"][:1].upper() + c["text"][1:]
            c["text"] = re.sub(r"([.?!] )([a-z])", lambda m: m.group(1) + m.group(2).upper(), c["text"])
        json.dump(caps, open(path, "w", encoding="utf-8"), ensure_ascii=False)
print("not found:", missing)
