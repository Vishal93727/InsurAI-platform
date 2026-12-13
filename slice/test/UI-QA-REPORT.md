# ClaimFlow slice: browser QA report

Headless Chromium only; Firefox and Safari engines are not installed in this environment and were not tested.

| ID | Test | Result |
| --- | --- | --- |
| UI-01 | Sign-in page is interactive in 98 ms and loads 3 files (71 KB of scripts and styles) | PASS |
| UI-02 | Accessibility basics on the sign-in page: labelled fields, named buttons, one h1, language, main landmark | PASS |
| UI-03 | Accessibility basics on the assistant page | PASS |
| UI-04 | Accessibility basics on the new-claim form | PASS |
| UI-05 | Keyboard only: type in the assistant and press Enter to send | PASS |
| UI-06 | Tab moves through the claim form fields in order (date, amount, description, create) | PASS |
| UI-07 | A focused button shows a visible focus indicator | PASS |
| UI-R320 | At 320px wide, 5 screens have no horizontal scrolling | PASS |
| UI-R390 | At 390px wide, 5 screens have no horizontal scrolling | PASS |
| UI-R768 | At 768px wide, 5 screens have no horizontal scrolling | PASS |
| UI-R1280 | At 1280px wide, 5 screens have no horizontal scrolling | PASS |
| UI-R1920 | At 1920px wide, 5 screens have no horizontal scrolling | PASS |
| UI-08 | On a phone every visible button, link and field is at least 32 px tall | PASS |
| UI-09 | Browser back and forward move between pages and keep the session | PASS |
| UI-10 | Refreshing the page keeps the user signed in | PASS |
| UI-11 | An unknown address shows a friendly message, not a blank page or an error | PASS |
| UI-12 | A staff address opened by a claimant, or with a bad id, gives a clear message and no stack trace | PASS |
| UI-13 | A claim that does not exist gives a plain 'not found' message | PASS |
| UI-14 | An invalid or expired session sends the user back to sign in | PASS |
| UI-15 | Double-clicking 'Create' makes exactly one claim | PASS |
| UI-16 | With the network down the user sees a clear problem message, and the page does not break | PASS |
| UI-17 | Hostile markup typed into a claim is displayed as text and never runs | PASS |
| UI-18 | Dark colour scheme renders readable text (body colours rgb(20, 24, 26) on rgb(232, 236, 238)) | PASS |
| UI-19 | At 200% zoom (640 px effective width) the sign-in page has no sideways scroll | PASS |
| UI-20 | No script errors in the browser console across the whole run | PASS |
