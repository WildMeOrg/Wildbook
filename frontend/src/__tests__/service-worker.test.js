/**
 * Issue #1759: the service worker called skipWaiting() as soon as it loaded, so a new build
 * took over every open tab and the page reloaded itself, losing half-typed sign-ins and match
 * selections.
 *
 * These tests run the real service-worker.js (with Workbox stubbed out) and check that nothing
 * in it activates a waiting worker: not loading it, not its lifecycle events, and not the
 * SKIP_WAITING message that pages from older releases still post when they see an update.
 */

jest.mock("workbox-core", () => ({
  clientsClaim: jest.fn(),
  cacheNames: { runtime: "workbox-runtime-test" },
}));
jest.mock("workbox-expiration", () => ({ ExpirationPlugin: jest.fn() }));
jest.mock("workbox-precaching", () => ({
  precacheAndRoute: jest.fn(),
  createHandlerBoundToURL: jest.fn(),
}));
jest.mock("workbox-routing", () => ({ registerRoute: jest.fn() }));
jest.mock("workbox-strategies", () => ({
  NetworkFirst: jest.fn(),
  StaleWhileRevalidate: jest.fn(),
}));

// Loads service-worker.js fresh and returns what it did to the worker global scope.
const loadWorker = () => {
  const listeners = {};
  const addEventListener = jest
    .spyOn(self, "addEventListener")
    .mockImplementation((type, fn) => {
      listeners[type] = listeners[type] || [];
      listeners[type].push(fn);
    });

  self.skipWaiting = jest.fn();
  self.__WB_MANIFEST = [];
  jest.spyOn(console, "log").mockImplementation(() => {});
  jest.isolateModules(() => {
    require("../service-worker");
  });
  addEventListener.mockRestore();

  // Fires an event at every listener the worker registered for it, and waits for whatever
  // those listeners handed to event.waitUntil().
  const dispatch = async (type, props = {}) => {
    const pending = [];
    const event = { ...props, waitUntil: (promise) => pending.push(promise) };

    (listeners[type] || []).forEach((fn) => fn(event));
    await Promise.all(pending);
  };

  return { dispatch, skipWaiting: self.skipWaiting };
};

afterEach(() => {
  jest.restoreAllMocks();
  delete self.skipWaiting;
  delete self.__WB_MANIFEST;
});

describe("service-worker.js", () => {
  it("does not activate itself when it loads", () => {
    const { skipWaiting } = loadWorker();

    expect(skipWaiting).not.toHaveBeenCalled();
  });

  it("does not activate itself while installing or activating", async () => {
    const { dispatch, skipWaiting } = loadWorker();

    await dispatch("install");
    await dispatch("activate");
    expect(skipWaiting).not.toHaveBeenCalled();
  });

  // Pages still running a release from before this fix post SKIP_WAITING the moment they
  // notice an update. The worker must not act on it, or the rollout itself reloads them.
  it.each([
    ["the SKIP_WAITING message older pages post", { type: "SKIP_WAITING" }],
    ["an unrelated message", { type: "SOMETHING_ELSE" }],
    ["a message with no type", {}],
    ["a message with no data", undefined],
  ])("does not activate itself on %s", async (_name, data) => {
    const { dispatch, skipWaiting } = loadWorker();

    await dispatch("message", { data });
    expect(skipWaiting).not.toHaveBeenCalled();
  });

  // Claiming is what lets the page that registered the very first worker be served by it
  // straight away; it is deliberately kept.
  it("still claims uncontrolled pages", () => {
    const { clientsClaim } = require("workbox-core");

    clientsClaim.mockClear();
    loadWorker();
    expect(clientsClaim).toHaveBeenCalledTimes(1);
  });
});
