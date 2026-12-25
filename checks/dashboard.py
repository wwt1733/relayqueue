"""Exercise the real packaged scheduler through its browser console."""

import os
from playwright.sync_api import sync_playwright, expect
from fixture import ROOT, server


def check():
    with server(demo=True) as client, sync_playwright() as p:
        browser = p.chromium.launch(
            channel=os.environ.get("BROWSER_CHANNEL"), headless=True
        )
        page = browser.new_page(
            viewport={"width": 1440, "height": 1060},
            locale="zh-CN",
            timezone_id="Asia/Shanghai",
        )
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(client.base)
        page.locator("#secret").fill(client.operator)
        page.locator("#access button.primary").click()
        expect(page.locator("#health")).to_have_text("运行中")
        page.locator("#toggle").click()
        expect(page.locator("#health")).to_have_text("暂停")
        page.locator("#demo").click()
        expect(page.locator("#rows tr")).to_have_count(9)
        page.locator("#toggle").click()
        expect(page.locator("#detail")).to_contain_text(
            "reused existing receipt", timeout=20000
        )
        expect(page.locator("#rows")).to_contain_text("死信")
        assert not page.locator("#error").is_visible(), page.locator(
            "#error"
        ).inner_text()
        if os.environ.get("SAVE_PREVIEW") == "1":
            path = ROOT / "sample" / "preview.png"
            path.parent.mkdir(exist_ok=True)
            page.screenshot(path=str(path))
        page.locator("#filter").select_option("DEAD")
        page.locator("#replay").click()
        expect(page.locator("#parent")).to_be_visible()
        page.locator("#parent").click()
        expect(page.locator("#replay")).to_be_visible()
        page.locator("#plan").click()
        page.locator("#planForm .primary").click()
        expect(page.locator("#schedules")).to_contain_text("Asia/Shanghai")
        page.locator("#schedules button").click()
        expect(page.locator("#schedules button")).to_have_text("启用")
        page.set_viewport_size({"width": 390, "height": 850})
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
        assert not errors, errors
        browser.close()
        print(
            "PASS: pause/resume, lost ack, history, dead-letter replay, plan and mobile layout"
        )


if __name__ == "__main__":
    check()
