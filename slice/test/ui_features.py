"""Browser test of member onboarding, the HR page and the staff-only document checks. Start a fresh server first.
Usage: python3 ui_features.py http://127.0.0.1:18080"""
import sys, os, re, tempfile
from playwright.sync_api import sync_playwright

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:18080"
DOCS = os.path.abspath("docs/demo/sample-documents")
PW = "Demo-pass-2026!"
passed, failed = 0, []

def check(name, ok, detail=""):
    global passed
    if ok: passed += 1; print("  ok   ", name)
    else: failed.append(name); print("  FAIL ", name, detail)

def login(page, email, pw=PW):
    page.goto(BASE + "/#/login"); page.wait_for_selector("#email")
    page.fill("#email", email); page.fill("#password", pw); page.click("#go"); page.wait_for_selector("#signout")

with sync_playwright() as p:
    b = p.chromium.launch()
    page = b.new_context(viewport={"width": 1280, "height": 900}).new_page()
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("dialog", lambda d: d.accept())

    print("HR page")
    login(page, "hr@acme-corp.test")
    check("HR sees a Members link, an ordinary member does not", page.locator("nav >> text=Members (HR)").count() == 1)
    page.click("nav >> text=Members (HR)"); page.wait_for_selector("#hr-upload")
    check("HR page shows the overview numbers", page.locator("#hr-stats .stat").count() == 5)
    check("with few claims the breakdown is hidden", "Fewer than 5 claims" in page.inner_text("#main"))
    page.click("#hr-upload")
    check("uploading with no file gives a plain message", "Choose a member list" in page.inner_text("#hr-msg"))
    f = tempfile.NamedTemporaryFile("w", suffix=".csv", delete=False); f.write("email,name\nneha.rao@acme-corp.test,Neha Rao\nnot-an-email,Bad Row\n"); f.close()
    page.set_input_files("#hr-file", f.name); page.click("#hr-upload"); page.wait_for_selector("#hr-table")
    row = page.inner_text("#hr-table")
    code = re.search(r"[A-Z2-9]{5}-[A-Z2-9]{5}", row)
    check("the result table lists each row and shows the one-time code once", code is not None and "not an e-mail address" in row, row)
    page.reload(); page.wait_for_selector("#hr-upload")
    check("after a reload the code is gone but the invitation is listed as invited", not re.search(r"[A-Z2-9]{5}-[A-Z2-9]{5}", page.inner_text("#main")) and "neha.rao@acme-corp.test" in page.inner_text("#hr-members"))
    page.click("#signout"); page.wait_for_selector("#email")

    print("Activation")
    page.click("#tab-activate")
    check("the invitation tab shows a code field", page.locator("#code").count() == 1)
    page.fill("#email", "neha.rao@acme-corp.test"); page.fill("#code", "AAAAA-AAAAA"); page.fill("#password", "Correct-horse-battery-7"); page.click("#go")
    page.wait_for_selector("#auth-msg .banner")
    check("a wrong code gives a plain message", "do not match" in page.inner_text("#auth-msg"))
    page.fill("#code", code.group(0)); page.click("#go")
    page.wait_for_selector("h1:has-text('Claim assistant')")
    check("the right code creates the account and lands on the assistant", page.locator("h1", has_text="Claim assistant").count() == 1)
    check("the new member does not see the HR link", page.locator("nav >> text=Members (HR)").count() == 0)
    page.goto(BASE + "/#/hr"); page.wait_for_timeout(500)
    check("the new member opening the HR address gets 'not found'", "does not exist" in page.inner_text("#main"))
    page.click("#signout"); page.wait_for_selector("#email")

    print("Document checks for staff")
    login(page, "rahul@acme-corp.test")
    page.goto(BASE + "/#/claims/new"); page.fill("#hospital", "ABC Hospital"); page.fill("#date", "2026-10-10"); page.fill("#amount", "38,000"); page.fill("#desc", "Appendectomy"); page.click("#create")
    page.wait_for_selector("#checklist")
    for name in ("hospital-bill-inflated.pdf", "discharge-summary.pdf"):
        page.set_input_files("#file", f"{DOCS}/{name}"); page.click("#upload"); page.wait_for_selector(f".doc >> text={name}")
    page.click("#submit"); page.wait_for_timeout(1500)
    claim_url = page.url
    check("the claimant's page shows no document checks", page.locator("#doc-checks").count() == 0 and "arithmetic" not in page.inner_text("#main").lower())
    page.click("#signout"); page.wait_for_selector("#email")
    login(page, "officer@claimflow.test")
    page.wait_for_selector("#queue, #queue-empty"); page.wait_for_timeout(500)
    page.click("#queue a:has-text('CLM-')"); page.wait_for_selector("#summary")
    check("the officer sees a Document checks card", page.locator("#doc-checks").count() == 1)
    check("it names the sub-total problem in plain words", "bill arithmetic" in page.inner_text("#doc-checks").lower() and "sub total" in page.inner_text("#doc-checks").lower(), page.inner_text("#doc-checks")[:200])
    page.screenshot(path="slice/test/screens/19-document-checks.png", full_page=True)
    check("no script errors", not errors, errors[:2])
    b.close()

print(f"\n{passed} UI checks passed, {len(failed)} failed")
sys.exit(1 if failed else 0)
