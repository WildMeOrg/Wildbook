/**
 * Issue #1759: the service worker called skipWaiting() as soon as it loaded, so a new build
 * took over every open tab; the page then reloaded itself, losing half-typed sign-ins and
 * match selections.
 *
 * These tests run the real service-worker.js (with Workbox stubbed out) and check that it
 * never calls skipWaiting(): not when it loads, not from a lifecycle event, and not in
 * response to the SKIP_WAITING message that pages from older releases still post when they
 * see an update.
 */

jest.mock("workbox-core", () => ({
  clientsClaim: jest.fn(),
  // Workbox's own wrapper counts as calling it too
  skipWaiting: () => globalThis.skipWaiting(),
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

  // Fires an event at every handler the worker set up for it (addEventListener with a
  // function or a handleEvent object, or the on<event> property). Then runs pending timers,
  // waits for the promises the handlers returned or gave to event.waitUntil(), and runs
  // timers once more for anything scheduled after those promises settled.
  const dispatch = async (type, props = {}) => {
    const pending = [];
    const event = {
      ...props,
      type,
      waitUntil: (promise) => pending.push(promise),
    };
    const handlers = [...(listeners[type] || []), self[`on${type}`]];

    handlers.forEach((handler) => {
      if (typeof handler === "function") {
        pending.push(handler.call(self, event));
      } else if (handler && typeof handler.handleEvent === "function") {
        pending.push(handler.handleEvent(event));
      }
    });
    jest.runAllTimers();
    await Promise.all(pending);
    jest.runAllTimers();
  };

  jest.runAllTimers();
  return { dispatch, skipWaiting: self.skipWaiting };
};

// A stand-in for the browser's Cache Storage holding the given URLs in the runtime cache.
const fakeCaches = (urls) => {
  const stored = urls.map((url) => ({ url }));
  const cache = {
    keys: jest.fn(async () => [...stored]),
    delete: jest.fn(async (request) => {
      stored.splice(stored.indexOf(request), 1);
      return true;
    }),
  };

  self.caches = { open: jest.fn(async () => cache) };
  return { remaining: () => stored.map(({ url }) => url) };
};

const handlerProperties = ["oninstall", "onactivate", "onmessage"];

beforeEach(() => {
  jest.useFakeTimers();
  fakeCaches([]);
});

afterEach(() => {
  jest.useRealTimers();
  jest.restoreAllMocks();
  delete self.skipWaiting;
  delete self.__WB_MANIFEST;
  delete self.caches;
  handlerProperties.forEach((name) => {
    self[name] = null;
  });
});

describe("service-worker.js", () => {
  it("does not call skipWaiting when it loads", () => {
    const { skipWaiting } = loadWorker();

    expect(skipWaiting).not.toHaveBeenCalled();
  });

  it("does not call skipWaiting while installing or activating", async () => {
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
  ])("does not call skipWaiting on %s", async (_name, data) => {
    const { dispatch, skipWaiting } = loadWorker();

    await dispatch("message", { data });
    expect(skipWaiting).not.toHaveBeenCalled();
  });

  // Claiming is what lets the page that registered the very first worker be served by it
  // straight away; that call is deliberately kept.
  it("still calls clientsClaim when it loads", () => {
    const { clientsClaim } = require("workbox-core");

    clientsClaim.mockClear();
    loadWorker();
    expect(clientsClaim).toHaveBeenCalledTimes(1);
  });
});

// Earlier releases cached every response that was not under /api/, including ones from other
// sites (map tiles, fonts). Those are removed when a worker with this fix takes over.
describe("service-worker.js cache tidy-up on activate", () => {
  it("removes responses cached from other sites and keeps Wildbook's own", async () => {
    const own = `${self.location.origin}/react/static/js/main.js`;
    const { remaining } = fakeCaches([
      "https://tile.example.org/5/10/12.png",
      own,
      "https://fonts.example.com/font.woff2",
    ]);
    const { dispatch } = loadWorker();

    await dispatch("activate");
    expect(self.caches.open).toHaveBeenCalledWith("workbox-runtime-test");
    expect(remaining()).toEqual([own]);
  });

  it("does not stop the worker activating when the cache cannot be read", async () => {
    self.caches = { open: jest.fn().mockRejectedValue(new Error("no storage")) };
    const { dispatch } = loadWorker();

    await expect(dispatch("activate")).resolves.toBeUndefined();
  });
});
