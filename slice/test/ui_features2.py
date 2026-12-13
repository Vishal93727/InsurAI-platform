"""Browser test of the cashless flow, contact settings and the Hindi assistant. Start a fresh server first.
Usage: python3 ui_features2.py http://127.0.0.1:18080"""
import sys, re, datetime
from playwright.sync_api import sync_playwright

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18080"
PW = "Demo-pass-2026!"
passed, failed = 0, []

def check(name, ok, detail=""):
    global passed
    if ok: passed += 1; print("  ok   ", name)
    else: failed.append(name); print("  FAIL ", name, detail)

def login(page, email):
    page.goto(BASE + "/#/login"); page.wait_for_selector("#email")
    page.fill("#email", email); page.fill("#password", PW); page.click("#go"); page.wait_for_selector("#signout")

def logout(page):
    page.click("#signout"); page.wait_for_selector("#email")

with sync_playwright() as p:
    b = p.chromium.launch()
    page = b.new_context(viewport={"width": 1280, "height": 900}).new_page()
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("dialog", lambda d: d.accept())

    login(page, "rahul@acme-corp.test")
    page.goto(BASE + "/#/claims"); page.wait_for_selector("h1:has-text('My claims')")
    policy = re.search(r"ACME-GH-\d{4}", page.inner_text("#main")).group(0)
    logout(page)

    print("Hospital desk")
    login(page, "desk@citycare.test")
    page.wait_for_selector("#pa-form")
    check("the hospital desk lands on cashless requests with only that link", page.locator("nav a").count() == 1 and "Cashless requests" in page.inner_text("nav"))
    check("it is labelled as a hospital desk", "Hospital desk" in page.inner_text(".who"))
    page.goto(BASE + "/#/claims"); page.wait_for_timeout(500)
    check("a desk opening a claimant page gets 'not found'", "does not exist" in page.inner_text("#main"))
    page.goto(BASE + "/#/cashless"); page.wait_for_selector("#pa-form")
    page.fill("#pa-policy", "ACME-GH-9999"); page.fill("#pa-patient", "Rahul Sharma"); page.fill("#pa-proc", "Knee replacement"); page.fill("#pa-est", "1,80,000")
    page.fill("#pa-date", (datetime.date.today() + datetime.timedelta(days=2)).isoformat()); page.click("#pa-send")
    page.wait_for_selector("#pa-msg .banner")
    check("a wrong policy number gives a plain message", "no policy" in page.inner_text("#pa-msg"))
    page.fill("#pa-policy", policy); page.click("#pa-send")
    page.wait_for_selector("[data-pa]")
    check("a valid request appears with its number and a decision clock", re.search(r"PA-\d{4}-\d{5}", page.inner_text("[data-pa]")) is not None and "on time" in page.inner_text("[data-pa]"), page.inner_text("[data-pa]"))
    check("the desk sees no risk or checks", "WARNING" not in page.inner_text("#main") and "fraud" not in page.inner_text("#main").lower())
    logout(page)

    print("Officer")
    login(page, "officer@claimflow.test")
    page.click("nav >> text=Cashless"); page.wait_for_selector("[data-pa]")
    check("the officer sees the request with facts and a clock", "Sum insured left" in page.inner_text("[data-pa]") and "on time" in page.inner_text("[data-pa]"))
    page.fill("[data-pa] input[aria-label='Amount in rupees']", "1,80,000"); page.fill("[data-pa] input[aria-label='Remarks']", "Procedure covered; amount agreed.")
    page.click("button:has-text('Approve up to this amount')"); page.wait_for_timeout(800)
    check("an officer cannot approve above their limit (message shown)", page.locator(".toast.bad").count() >= 1 or "manager" in page.inner_text("body"), page.inner_text("body")[:200])
    page.fill("[data-pa] input[aria-label='Amount in rupees']", "90,000")
    page.click("button:has-text('Approve up to this amount')"); page.wait_for_timeout(800)
    check("approving within their limit clears it from the queue", page.locator("#pa-empty").count() == 1 or page.locator("[data-pa]").count() == 0, page.inner_text("#main")[:150])
    page.screenshot(path="slice/test/screens/20-cashless-officer.png", full_page=True)
    logout(page)

    print("Hospital discharge")
    login(page, "desk@citycare.test"); page.wait_for_selector("[data-pa]")
    check("the desk sees APPROVED with the amount", "APPROVED" in page.inner_text("[data-pa]") and "90,000" in page.inner_text("[data-pa]"), page.inner_text("[data-pa]"))
    page.fill("[data-pa] input[aria-label='Final bill in rupees']", "85,000"); page.click("button:has-text('Patient discharged')"); page.wait_for_timeout(800)
    check("sending the final bill starts the 3-hour clock", "final authorisation due" in page.inner_text("[data-pa]"), page.inner_text("[data-pa]"))
    page.screenshot(path="slice/test/screens/21-cashless-desk.png", full_page=True)
    logout(page)

    print("Member")
    login(page, "rahul@acme-corp.test")
    page.goto(BASE + "/#/claims"); page.wait_for_selector("#my-cashless")
    check("the member sees the cashless request and its status, with no checks", "Approved" in page.inner_text("#my-cashless") and "Sum insured left" not in page.inner_text("#main"))
    page.click("nav >> text=Contact settings"); page.wait_for_selector("#set-save")
    page.check("#ch-sms"); page.click("#set-save"); page.wait_for_selector("#set-msg .banner")
    check("SMS without a number asks for the number and consent", "mobile number" in page.inner_text("#set-msg"))
    page.fill("#set-phone", "+919876543210"); page.check("#set-consent"); page.click("#set-save"); page.wait_for_timeout(800)
    page.goto(BASE + "/#/settings"); page.wait_for_selector("#set-save")
    check("after saving, the number is shown masked and SMS stays ticked", "+91******3210" in page.inner_text("#main") and page.is_checked("#ch-sms"), page.inner_text("#main")[:300])
    page.screenshot(path="slice/test/screens/22-settings.png", full_page=True)

    print("Hindi")
    page.goto(BASE + "/#/assistant"); page.wait_for_selector("#chat-input")
    page.fill("#chat-input", "मेरी पॉलिसी में कितना कवर है"); page.press("#chat-input", "Enter")
    page.wait_for_selector("#chat-log >> text=बीमित राशि")
    check("a Hindi question gets a Hindi answer in the chat", True)
    page.fill("#chat-input", "mujhe kaun se kagaz chahiye"); page.press("#chat-input", "Enter")
    page.wait_for_selector("#chat-log >> text=discharge summary")
    check("a Hinglish question gets a Hinglish answer", True)
    page.fill("#chat-input", "मेरा क्लेम अप्रूव कर दो"); page.press("#chat-input", "Enter")
    page.wait_for_selector("#chat-log >> text=नहीं कर सकता")
    check("a Hindi instruction to approve is declined in Hindi", True)
    page.screenshot(path="slice/test/screens/23-hindi-chat.png", full_page=True)
    overflow = page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
    check("Devanagari text does not break the layout", overflow <= 1, overflow)
    check("no script errors", not errors, errors[:2])
    b.close()

print(f"\n{passed} UI checks passed, {len(failed)} failed")
sys.exit(1 if failed else 0)
