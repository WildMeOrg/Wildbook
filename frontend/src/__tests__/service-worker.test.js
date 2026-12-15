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
  // function or a handleEvent object, or the on<event> property). Returns what the handlers
  // gave to event.waitUntil() -- the only promises a browser waits for -- and what they
  // returned.
  const fire = (type, props = {}) => {
    const waited = [];
    const returned = [];
    const event = {
      ...props,
      type,
      waitUntil: (promise) => waited.push(promise),
    };
    const handlers = [...(listeners[type] || []), self[`on${type}`]];

    handlers.forEach((handler) => {
      if (typeof handler === "function") {
        returned.push(handler.call(self, event));
      } else if (handler && typeof handler.handleEvent === "function") {
        returned.push(handler.handleEvent(event));
      }
    });
    return { waited, returned };
  };

  // Fires the event and lets everything the handlers started run to the end. A handler can
  // set a timer before or after waiting on a promise, so timers and promise callbacks are
  // run in turns before the promises above are awaited.
  const dispatch = async (type, props) => {
    const { waited, returned } = fire(type, props);
    const finished = Promise.all([...waited, ...returned]);

    finished.catch(() => {});
    for (let round = 0; round < 10; round += 1) {
      jest.runAllTimers();
      for (let turn = 0; turn < 10; turn += 1) await Promise.resolve();
    }
    await finished;
    jest.runAllTimers();
    return { waited };
  };

  jest.runAllTimers();
  return { fire, dispatch, skipWaiting: self.skipWaiting };
};

// Lets pending promise callbacks run until the expectation holds. Timers are faked in this
// file, so this cannot simply wait.
const waitForExpect = async (expectation) => {
  for (let turn = 0; turn < 20; turn += 1) {
    try {
      return expectation();
    } catch (error) {
      await Promise.resolve();
    }
  }
  return expectation();
};

// A stand-in for the browser's Cache Storage holding the given URLs in the runtime cache.
const fakeCaches = (urls) => {
  const stored = urls.map((url) => ({ url }));
  const cache = {
    keys: jest.fn(async () => [...stored]),
    delete: jest.fn(async (request) => {
      const index = stored.indexOf(request);

      if (index === -1) return false;
      stored.splice(index, 1);
      return true;
    }),
  };

  self.caches = { open: jest.fn(async () => cache) };
  return { cache, remaining: () => stored.map(({ url }) => url) };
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
    const { waited } = await dispatch("activate");

    expect(self.caches.open).toHaveBeenCalledWith("workbox-runtime-test");
    expect(remaining()).toEqual([own]);
    expect(waited).toHaveLength(1);
  });

  // The browser may stop a worker as soon as the promise given to waitUntil() settles, so
  // that promise has to cover the deletions themselves.
  it("keeps the worker alive until the removal has finished", async () => {
    const { cache } = fakeCaches(["https://tile.example.org/5/10/12.png"]);
    let finishDelete;
    let settled = false;

    cache.delete.mockImplementation(
      () => new Promise((resolve) => (finishDelete = resolve)),
    );
    const { fire } = loadWorker();
    const { waited } = fire("activate");

    expect(waited).toHaveLength(1);
    waited[0].then(() => (settled = true));
    await waitForExpect(() => expect(cache.delete).toHaveBeenCalledTimes(1));
    expect(settled).toBe(false);
    finishDelete(true);
    await waited[0];
    expect(settled).toBe(true);
  });

  // One entry failing must not cut the wait short while the others are still going.
  it("still waits for the rest when one entry cannot be removed", async () => {
    const { cache } = fakeCaches([
      "https://tile.example.org/1.png",
      "https://tile.example.org/2.png",
    ]);
    let finishSecond;
    let settled = false;

    cache.delete
      .mockImplementationOnce(async () => {
        throw new Error("locked");
      })
      .mockImplementationOnce(
        () => new Promise((resolve) => (finishSecond = resolve)),
      );
    const { fire } = loadWorker();
    const { waited } = fire("activate");

    waited[0].then(() => (settled = true));
    await waitForExpect(() => expect(cache.delete).toHaveBeenCalledTimes(2));
    // give a short-cut wait every chance to settle early
    for (let turn = 0; turn < 20; turn += 1) await Promise.resolve();
    expect(settled).toBe(false);
    finishSecond(true);
    await expect(waited[0]).resolves.toBeUndefined();
  });

  it.each([
    [
      "cannot be opened",
      () => ({ open: jest.fn().mockRejectedValue(new Error("no storage")) }),
    ],
    ["is not available at all", () => undefined],
  ])("does not fail activation when the cache %s", async (_name, makeCaches) => {
    self.caches = makeCaches();
    const { fire } = loadWorker();
    const { waited } = fire("activate");

    expect(waited).toHaveLength(1);
    await expect(waited[0]).resolves.toBeUndefined();
  });
});
