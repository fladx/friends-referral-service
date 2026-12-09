const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { chromium } = require("playwright");

const baseUrl = process.env.DEMO_URL || "http://127.0.0.1:8080/";

async function operation(page, method, path, status, perform) {
  const [response] = await Promise.all([
    page.waitForResponse(response => response.request().method() === method
      && path.test(new URL(response.url()).pathname)),
    perform(),
  ]);
  assert.equal(response.status(), status, `${method} ${response.url()}`);
  return status === 204 ? undefined : response.json();
}

async function visibleValue(page, selector, expected) {
  await page.waitForFunction(([selector, expected]) => {
    const element = document.querySelector(selector);
    return element?.textContent.trim() === String(expected) && !!element.getClientRects().length;
  }, [selector, expected]);
}

async function createProfile(page, login) {
  await page.locator("#login").fill(login);
  return operation(page, "POST", /^\/api\/users$/, 200, () => page.locator("#register").click());
}

async function active(page, id) {
  await page.locator("#profile-select").selectOption(id);
}

async function sendRequest(page, login) {
  await page.locator("#friend-login").fill(login);
  return operation(page, "POST", /^\/api\/friend-requests$/, 200,
    () => page.locator("#send-request").click());
}

async function checkWidth(page) {
  const ok = await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth);
  assert.ok(ok, "The page overflows its viewport");
}

async function main() {
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    page.setDefaultTimeout(12000);
    const errors = [];
    page.on("pageerror", error => errors.push(error.message));
    assert.equal((await page.goto(baseUrl)).status(), 200);
    await checkWidth(page);
    const suffix = randomUUID().slice(0, 8);
    const hostLogin = `Алиса + A&B=С ${suffix}`;
    const guestLogin = `Борис ${suffix}`;
    const host = await createProfile(page, hostLogin);
    assert.equal(host.inviterId, null);
    await visibleValue(page, "#referral-code", host.referralCode);

    const invitation = new URL(await page.locator("#referral-link").inputValue());
    assert.equal(invitation.origin, new URL(baseUrl).origin);
    assert.equal(invitation.searchParams.get("ref"), host.referralCode);
    await page.goto(invitation.href);
    assert.equal(await page.locator("#referral-code-input").inputValue(), host.referralCode);
    const guest = await createProfile(page, guestLogin);
    assert.equal(guest.inviterId, host.id);

    // Both status changes must follow actual HTTP writes from the correct active profiles.
    const first = await sendRequest(page, hostLogin);
    assert.equal(first.senderId, guest.id);
    assert.equal(first.recipientId, host.id);
    await active(page, host.id);
    await visibleValue(page, "#invitee-count", 1);
    await visibleValue(page, "#incoming-count", 1);
    await page.locator("#incoming").getByText(guestLogin, { exact: true }).waitFor();
    const decisionPath = /^\/api\/friend-requests\/[^/]+\/decision$/;
    assert.equal((await operation(page, "PUT", decisionPath, 200,
      () => page.locator("#incoming").getByRole("button", { name: "Отклонить" }).click())).status, "rejected");
    await visibleValue(page, "#incoming-count", 0);
    await visibleValue(page, "#friend-count", 0);

    await active(page, guest.id);
    const second = await sendRequest(page, hostLogin);
    assert.notEqual(second.id, first.id);
    await active(page, host.id);
    await visibleValue(page, "#incoming-count", 1);
    assert.equal((await operation(page, "PUT", decisionPath, 200,
      () => page.locator("#incoming").getByRole("button", { name: "Принять" }).click())).status, "accepted");
    await visibleValue(page, "#friend-count", 1);
    await active(page, guest.id);
    await page.locator("#friends").getByText(hostLogin, { exact: true }).waitFor();
    await visibleValue(page, "#friend-count", 1);
    await active(page, host.id);
    await operation(page, "DELETE", /^\/api\/friends\/[^/]+$/, 204,
      () => page.locator("#friends").getByRole("button", { name: /^Удалить/ }).click());
    await visibleValue(page, "#friend-count", 0);
    await visibleValue(page, "#invitee-count", 1);
    await page.reload();
    assert.equal(await page.locator("#profile-select").inputValue(), host.id);
    await visibleValue(page, "#invitee-count", 1);
    assert.deepEqual(errors, []);

    const mobile = await browser.newPage({ viewport: { width: 375, height: 812 }, isMobile: true });
    await mobile.goto(baseUrl);
    await checkWidth(mobile);
    await createProfile(mobile, `Гость ${suffix}`);
    await checkWidth(mobile);
    console.log("OK: site registration and referral link, escaped login search, profile switching, friendship and mobile layout");
  } finally {
    await browser.close();
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
