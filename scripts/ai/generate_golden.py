#!/usr/bin/env python3
"""Generates the synthetic golden set used to evaluate document extraction.

Every hospital, patient and invoice here is invented. The set is seeded, so regenerating it gives the same file.
About a tenth of the bills are deliberately hard (amounts only in words, awkward labels, OCR-style noise) so the
measured accuracy reflects the method's limits instead of flattering it.

    python3 scripts/ai/generate_golden.py > backend/src/test/resources/ai-golden/cases.jsonl
"""
import json
import random
from datetime import date, timedelta

random.seed(20261122)
HOSPITALS = ["ABC Hospital", "Sunrise Multispeciality Hospital", "City Care Clinic", "Lotus Nursing Home",
             "Greenfield Medical Centre", "Apex Healthcare", "Saraswati Memorial Hospital", "Harmony Health Care",
             "Riverside Clinic", "Orchid Super Speciality Hospital"]
PATIENTS = ["Rahul Sharma", "Priya Nair", "Amit Deshmukh", "Sunita Rao", "Vikram Singh", "Neha Kulkarni",
            "Arjun Mehta", "Kavita Iyer", "Rohan Gupta", "Anita Das"]
INV_LABELS = ["Invoice No", "Invoice No.", "Invoice Number", "Bill No", "Bill Number", "Receipt No", "Bill #", "Invoice #"]
TOTAL_LABELS = ["Grand Total", "Net Payable", "Total Amount", "Amount Payable", "TOTAL", "Total Bill Amount"]
ITEMS = ["Room charges", "Surgeon fees", "Anaesthesia", "Medicines", "Consumables", "Diagnostics", "Nursing", "OT charges"]


def indian(n):
    s = f"{n:.2f}"
    whole, frac = s.split(".")
    if len(whole) > 3:
        head, tail = whole[:-3], whole[-3:]
        parts = []
        while len(head) > 2:
            parts.insert(0, head[-2:])
            head = head[:-2]
        if head:
            parts.insert(0, head)
        whole = ",".join(parts + [tail])
    return whole, frac


def money(n):
    whole, frac = indian(n)
    style = random.choice(["rupee", "rs", "inr", "plain", "slash"])
    if style == "rupee":
        return f"\u20b9{whole}.{frac}"
    if style == "rs":
        return f"Rs. {whole}/-"
    if style == "inr":
        return f"INR {whole}.{frac}"
    if style == "slash":
        return f"{whole}/-"
    return f"{whole}.{frac}"


def fmt_date(d):
    return random.choice([d.strftime("%d-%m-%Y"), d.strftime("%d/%m/%Y"), d.strftime("%Y-%m-%d"),
                          d.strftime("%d %b %Y"), d.strftime("%d %B %Y"), d.strftime("%d.%m.%Y")])


def bill(hard):
    hosp, pat = random.choice(HOSPITALS), random.choice(PATIENTS)
    inv = random.choice([f"INV-2026-{random.randint(1,9999):03d}", f"B/2026/{random.randint(1,12):02d}/{random.randint(100,9999)}",
                         f"RC-{random.randint(10000,99999)}", f"HB{random.randint(10000,99999)}",
                         f"2026-OPD-{random.randint(100,999):04d}"])
    bd = date(2026, 1, 1) + timedelta(days=random.randint(0, 300))
    items = [(random.choice(ITEMS), random.randint(5, 400) * 100) for _ in range(random.randint(2, 5))]
    sub = sum(v for _, v in items)
    gst = random.choice([0, round(sub * 0.05), round(sub * 0.12)])
    total = sub + gst
    lines = [hosp, f"{random.randint(1,99)}, Station Road, Pune {random.randint(411001,411060)}", random.choice(["TAX INVOICE", "BILL", "HOSPITAL BILL"])]
    inv_label = random.choice(INV_LABELS)
    lines.append(f"{inv_label}: {inv}")
    date_label = random.choice(["Bill Date", "Invoice Date", "Date of Bill"])
    lines.append(f"{date_label}: {fmt_date(bd)}")
    lines.append(f"Patient Name: {pat}")
    if random.random() < .6:
        lines.append(f"Admission Date: {fmt_date(bd - timedelta(days=3))}")
        lines.append(f"Discharge Date: {fmt_date(bd)}")
    for name, v in items:
        lines.append(f"{name:<28}{money(v)}")
    lines.append(f"Sub Total{'':<19}{money(sub)}")
    if gst:
        lines.append(f"GST{'':<25}{money(gst)}")
    if random.random() < .4:
        lines.append(f"Advance Paid{'':<16}{money(random.randint(1, 20) * 1000)}")
    tl = random.choice(TOTAL_LABELS)
    if hard:
        kind = random.choice(["words", "label", "ocr"])
        if kind == "words":
            lines.append("Amount in words: Forty Five Thousand Rupees Only")
            # no numeric total is printed anywhere; the reader should not invent one, so this counts as a miss
            lines = [l for l in lines if not l.startswith(("Sub Total", "GST"))]
        elif kind == "label":
            lines.append(f"Kindly remit {money(total)} at the counter")
        else:
            lines = [l.replace("o", "0").replace("l", "1") if "Bill" in l else l for l in lines]
            lines.append(f"{tl}: {money(total)}")
    else:
        lines.append(f"{tl}: {money(total)}")
    # Amounts above are rupees; the platform works in paise.
    expected = {"documentType": "MEDICAL_BILL", "hospitalName": hosp, "invoiceNumber": inv, "billDate": bd.isoformat(),
                "totalAmountMinor": int(total) * 100, "patientName": pat}
    return "\n".join(lines), expected, hard


def other(kind):
    hosp, pat = random.choice(HOSPITALS), random.choice(PATIENTS)
    if kind == "DISCHARGE_SUMMARY":
        t = [hosp, "DISCHARGE SUMMARY", f"Patient Name: {pat}", f"Date of Admission: {fmt_date(date(2026, 3, 1))}",
             f"Date of Discharge: {fmt_date(date(2026, 3, 5))}", "Diagnosis at discharge: community acquired pneumonia.",
             "Condition at discharge: stable. Discharge advice: complete antibiotics."]
    elif kind == "PRESCRIPTION":
        t = [f"Dr. {random.choice(['Mehta','Kapoor','Reddy'])}, {hosp}", "Prescription", f"Patient: {pat}", "Rx",
             "Tab. Paracetamol 500 mg twice daily after food", "Cap. Omeprazole 20 mg once daily"]
    else:
        t = [hosp, "LABORATORY REPORT", f"Patient Name: {pat}", "Test Result: Haemoglobin 13.1 g/dL",
             "Reference range: 12.0 - 15.5 g/dL", "Specimen: venous blood"]
    return "\n".join(t), {"documentType": kind, "hospitalName": hosp, "patientName": pat}, False


cases = []
for i in range(90):
    text, exp, hard = bill(hard=(i % 10 == 9))
    cases.append({"id": f"bill-{i:03d}", "hard": hard, "text": text, "expected": exp})
for kind, n in (("DISCHARGE_SUMMARY", 10), ("PRESCRIPTION", 10), ("DIAGNOSTIC_REPORT", 10)):
    for i in range(n):
        text, exp, hard = other(kind)
        cases.append({"id": f"{kind.lower()}-{i:03d}", "hard": hard, "text": text, "expected": exp})
for c in cases:
    print(json.dumps(c, ensure_ascii=False))
