# -*- coding: utf-8 -*-
# T06627 / T06628 真实浏览器交互验收脚本（Playwright + Chromium 无头）
# 用法：先确认 MTask Web 可访问（默认 http://127.0.0.1:39877/），本机已安装 playwright 与 Chromium：
#   python verify_t06627_t06628.py
# 可选环境变量：MTASK_BASE / BROWSER_EXE / PLAYWRIGHT_PKG_DIR（playwright 临时安装目录）
# 输出：脚本同目录下 evidence.json 与全部 PNG 截图（每次运行覆盖为最新结果）
import sys, json, os
_pkg = os.environ.get("PLAYWRIGHT_PKG_DIR")
if _pkg and os.path.isdir(_pkg):
    sys.path.insert(0, _pkg)
from playwright.sync_api import sync_playwright

EXE = os.environ.get("BROWSER_EXE", r"ACCT-sha256-79e8b1ee\AppData\Local\ms-playwright\chromium-1255\chrome-win64\chrome.exe")
BASE = os.environ.get("MTASK_BASE", "http://127.0.0.1:39877/")
PID = "afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a"
OUT = os.path.dirname(os.path.abspath(__file__))
os.makedirs(OUT, exist_ok=True)
report = {"meta": {}, "t06627": {}, "t06628": {}}

JS_627 = """() => {
  const vis = el => !!el && !el.hidden && el.offsetParent !== null && getComputedStyle(el).visibility !== 'hidden';
  const caps = document.querySelector('#workbench-sheet-capabilities');
  const funcs = document.querySelector('#workbench-sheet-functions');
  const tb = document.querySelector('[data-ai-analysis-toolbar]');
  const panelText = el => el ? el.innerText : '';
  return {
    tabs: [...document.querySelectorAll('.workbench-sheet-tab')].map(b => ({id: b.id, text: b.innerText.replace(/\\s+/g,' ').trim(), selected: b.getAttribute('aria-selected')})),
    capsExists: !!caps, capsHidden: caps ? caps.hasAttribute('hidden') : null, capsVisible: vis(caps),
    funcsExists: !!funcs, funcsHidden: funcs ? funcs.hasAttribute('hidden') : null, funcsVisible: vis(funcs),
    toolbarCount: document.querySelectorAll('[data-ai-analysis-toolbar]').length,
    toolbarInCaps: !!(caps && caps.querySelector('[data-ai-analysis-toolbar]')),
    toolbarInFuncs: !!(funcs && funcs.querySelector('[data-ai-analysis-toolbar]')),
    toolbarVisible: vis(tb),
    capsHasCycle: /报表周期/.test(panelText(caps)),
    funcsHasCycle: /报表周期/.test(panelText(funcs)),
    capsHasDaily: /日报/.test(panelText(caps)),
    funcsHasDaily: /日报/.test(panelText(funcs)),
    sessionSheet: sessionStorage.getItem('mtask.report.workbench.sheet'),
    localSheet: localStorage.getItem('mtask.report.workbench.sheet'),
    tabTransition: (() => { const b = document.querySelector('#workbench-tab-functions'); if (!b) return null; const cs = getComputedStyle(b); return cs.transitionDuration + ' / ' + cs.animationName; })(),
    panelTransition: (() => { const el = document.querySelector('#workbench-sheet-functions'); if (!el) return null; const cs = getComputedStyle(el); return cs.transitionDuration + ' / ' + cs.animationName; })(),
    activeId: document.activeElement ? document.activeElement.id : ''
  };
}"""

JS_628 = """() => {
  const vis = el => !!el && el.offsetParent !== null && getComputedStyle(el).visibility !== 'hidden';
  const sw = document.querySelector('[data-t06480="scope-switcher"]');
  return {
    hash: location.hash,
    activeGroup: (document.querySelector('.mt-top-group')?.innerText || '').trim(),
    scopeCount: document.querySelectorAll('[data-t06480="scope-switcher"]').length,
    scopeVisible: vis(sw),
    dimButtons: [...document.querySelectorAll('[data-scope-dimension]')].map(b => ({dim: b.getAttribute('data-scope-dimension'), pressed: b.getAttribute('aria-pressed'), text: b.innerText.trim(), visible: vis(b)})),
    productSelectCount: document.querySelectorAll('[data-t06480="product-select"]').length,
    productSelectVisible: vis(document.querySelector('[data-t06480="product-select"]')),
    scopeCollapsedNotice: document.querySelector('[data-t06480="scope-collapsed"]')?.innerText?.trim() || null,
    localScope: localStorage.getItem('mtask.activeScope.v1')
  };
}"""

def show_sheet_header(pg):
    pg.evaluate("""() => { const el = document.querySelector('[data-t06580="workbench-sheet-header"]'); if (el) el.scrollIntoView({block:'center'}); }""")
    pg.wait_for_timeout(300)

def dismiss_guide(pg, shot_path=None):
    """首次进入页面会出现「XX · 使用向导」模态框（新手引导），真实用户需点击「跳过」/关闭后才可操作页签。
    同一浏览器会话中可能先后出现多个页面各自的向导，循环处理。"""
    infos = []
    for cycle in range(4):
        dlg = pg.locator('dialog[open][aria-label*="向导"]')
        try:
            dlg.wait_for(state="visible", timeout=2500 if cycle == 0 else 800)
        except Exception:
            break
        info = {"shown": True, "label": dlg.get_attribute("aria-label"),
                "textHead": dlg.inner_text()[:160],
                "buttons": dlg.locator("button").evaluate_all("els => els.map(b => b.getAttribute('aria-label') || b.innerText.trim())")}
        if shot_path and cycle == 0:
            pg.screenshot(path=shot_path)
        pg.locator('dialog[open][aria-label*="向导"] button[aria-label="跳过"]').click()
        pg.wait_for_timeout(500)
        info["closedAfterSkip"] = pg.locator('dialog[open]').count() == 0
        info["localStorageKeysAfterSkip"] = pg.evaluate("Object.keys(localStorage)")
        infos.append(info)
    if not infos:
        return {"shown": False}
    return {"shown": True, "count": len(infos), "dialogs": infos}

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=EXE, headless=True, args=["--no-sandbox", "--disable-gpu"])
    report["meta"] = {"browser": "Chromium (Playwright, headless)", "url": BASE, "projectId": PID,
                      "userAgent": "Playwright/Chromium", "ranAt": "2026-12-16"}

    # ---- T06627: 能力中心页签化 + 报表周期组件归位 ----
    for (w, h) in [(1440, 900), (1024, 768)]:
        ctx = b.new_context(viewport={"width": w, "height": h})
        pg = ctx.new_page()
        errs = []
        pg.on("pageerror", lambda e: errs.append(str(e)))
        pg.goto(BASE + "#/project/" + PID + "/report", wait_until="domcontentloaded")
        pg.wait_for_selector('[data-t06580="workbench-sheet-header"]', timeout=20000)
        pg.wait_for_timeout(1200)
        shot_guide = os.path.join(OUT, f"t06627-{w}x{h}-00-onboarding-guide.png") if (w, h) == (1440, 900) else None
        guide = dismiss_guide(pg, shot_guide)
        show_sheet_header(pg)
        s = {}
        s["onboardingOnFirstVisit"] = guide
        s["default"] = pg.evaluate(JS_627)
        pg.screenshot(path=os.path.join(OUT, f"t06627-{w}x{h}-01-default-capabilities.png"))
        pg.locator("#workbench-tab-functions").click()
        pg.wait_for_timeout(400)
        s["after_click_functions"] = pg.evaluate(JS_627)
        show_sheet_header(pg)
        pg.screenshot(path=os.path.join(OUT, f"t06627-{w}x{h}-02-functions.png"))
        pg.locator("#workbench-tab-capabilities").click()
        pg.wait_for_timeout(400)
        s["after_click_capabilities"] = pg.evaluate(JS_627)
        show_sheet_header(pg)
        pg.screenshot(path=os.path.join(OUT, f"t06627-{w}x{h}-03-back-capabilities.png"))
        # 键盘左右箭头切换
        pg.locator("#workbench-tab-capabilities").focus()
        pg.keyboard.press("ArrowRight")
        pg.wait_for_timeout(350)
        s["after_key_arrow_right"] = pg.evaluate(JS_627)
        pg.keyboard.press("ArrowLeft")
        pg.wait_for_timeout(350)
        s["after_key_arrow_left"] = pg.evaluate(JS_627)
        # 会话级持久化：切到功能卡片后刷新，应恢复功能卡片
        pg.locator("#workbench-tab-functions").click()
        pg.wait_for_timeout(300)
        pg.reload(wait_until="domcontentloaded")
        pg.wait_for_selector('[data-t06580="workbench-sheet-header"]', timeout=20000)
        pg.wait_for_timeout(1200)
        s["reload_guides"] = dismiss_guide(pg)
        s["after_reload_with_functions_selected"] = pg.evaluate(JS_627)
        s["pageErrors"] = errs
        report["t06627"][f"{w}x{h}"] = s
        ctx.close()

    # ---- T06628: 项目/产品选项仅限测试菜单 ----
    for (w, h) in [(1440, 900), (1024, 768)]:
        ctx = b.new_context(viewport={"width": w, "height": h})
        pg = ctx.new_page()
        errs = []
        pg.on("pageerror", lambda e: errs.append(str(e)))
        s = {}

        pg.goto(BASE + "#/project/" + PID + "/tasks", wait_until="domcontentloaded")
        pg.wait_for_timeout(1800)
        s["tasks_guides"] = dismiss_guide(pg)
        pg.wait_for_timeout(500)
        s["tasks"] = pg.evaluate(JS_628)
        pg.screenshot(path=os.path.join(OUT, f"t06628-{w}x{h}-01-tasks.png"))

        pg.goto(BASE + "#/project/" + PID + "/report", wait_until="domcontentloaded")
        pg.wait_for_timeout(1500)
        s["report_guide"] = dismiss_guide(pg)
        pg.wait_for_timeout(400)
        s["report"] = pg.evaluate(JS_628)
        pg.screenshot(path=os.path.join(OUT, f"t06628-{w}x{h}-02-report.png"))

        pg.goto(BASE + "#/project/" + PID + "/test-dashboard", wait_until="domcontentloaded")
        pg.wait_for_selector('[data-t06480="scope-switcher"]', timeout=20000)
        pg.wait_for_timeout(1200)
        s["test_dashboard_guides"] = dismiss_guide(pg)
        pg.wait_for_timeout(400)
        s["test_dashboard_project"] = pg.evaluate(JS_628)
        pg.screenshot(path=os.path.join(OUT, f"t06628-{w}x{h}-03-test-project.png"))

        pg.locator('[data-scope-dimension="product"]').click()
        pg.wait_for_timeout(500)
        s["test_dashboard_after_click_product"] = pg.evaluate(JS_628)
        pg.screenshot(path=os.path.join(OUT, f"t06628-{w}x{h}-04-test-product.png"))

        # 测试组内切子页签，产品维度应保持
        try:
            pg.locator('.mt-top-tabs .mt-top-tab', has_text="测试地图").first.click()
            pg.wait_for_timeout(900)
            s["test_map_guides"] = dismiss_guide(pg)
            pg.wait_for_timeout(400)
            s["test_map_after_product"] = pg.evaluate(JS_628)
        except Exception as e:
            s["test_map_after_product"] = {"error": str(e)}

        # 真实点击左侧一级导航「任务」，离开测试组应自动回项目维度
        pg.locator('nav[aria-label="一级导航"] button.mt-nav-item[aria-label="任务"]').click()
        pg.wait_for_timeout(700)
        s["tasks_after_product_guides"] = dismiss_guide(pg)
        pg.wait_for_timeout(300)
        s["tasks_after_product"] = pg.evaluate(JS_628)
        pg.screenshot(path=os.path.join(OUT, f"t06628-{w}x{h}-05-tasks-after-product.png"))

        # 再从左侧导航回「测试」
        pg.locator('nav[aria-label="一级导航"] button.mt-nav-item[aria-label="测试"]').click()
        pg.wait_for_timeout(900)
        s["test_returned"] = pg.evaluate(JS_628)
        pg.screenshot(path=os.path.join(OUT, f"t06628-{w}x{h}-06-test-returned-project.png"))

        s["pageErrors"] = errs
        report["t06628"][f"{w}x{h}"] = s
        ctx.close()

    b.close()

with open(os.path.join(OUT, "evidence.json"), "w", encoding="utf-8") as f:
    json.dump(report, f, ensure_ascii=False, indent=2)

def brief(s):
    return {k: s.get(k) for k in ["tabs", "capsVisible", "funcsVisible", "capsHidden", "funcsHidden", "toolbarCount", "toolbarInCaps", "toolbarInFuncs", "capsHasCycle", "funcsHasCycle", "funcsHasDaily", "sessionSheet", "activeId"]}

for vp, s in report["t06627"].items():
    print("== T06627", vp, "errors:", s["pageErrors"])
    for k in ["default", "after_click_functions", "after_click_capabilities", "after_key_arrow_right", "after_key_arrow_left", "after_reload_with_functions_selected"]:
        print("  ", k, json.dumps(brief(s[k]), ensure_ascii=False))
for vp, s in report["t06628"].items():
    print("== T06628", vp, "errors:", s["pageErrors"])
    for k in ["tasks", "report", "test_dashboard_project", "test_dashboard_after_click_product", "test_map_after_product", "tasks_after_product", "test_returned"]:
        print("  ", k, json.dumps(s.get(k), ensure_ascii=False))