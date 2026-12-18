/**
 * When does a page learn that a new Wildbook version is waiting?
 *
 * The page that is open while the new version downloads sees it arrive. A page opened
 * afterwards does not -- the download already finished -- so registration also has to look at
 * where things stand when the page loads. Without that, only one tab showed the "update
 * available" notice even though it asks the user to close all of them.
 */

const realEnv = process.env;

// A stand-in for one service worker, with the state it is in.
const makeWorker = (state) => ({ state, onstatechange: null });

// Registers with a fake browser and returns the callbacks plus the fake registration.
// `active` is the version already in use, if any; `controller` is whether this page runs
// under it (a page reloaded with shift held does not).
const register = async ({
  active = null,
  controller = active,
  installing = null,
  waiting = null,
}) => {
  const registration = { active, installing, waiting, onupdatefound: null };
  const onUpdate = jest.fn();
  const onSuccess = jest.fn();

  Object.defineProperty(navigator, "serviceWorker", {
    configurable: true,
    value: {
      controller,
      register: jest.fn().mockResolvedValue(registration),
      ready: new Promise(() => {}),
    },
  });
  // jsdom runs on localhost, where registration first checks the worker script exists
  global.fetch = jest.fn().mockResolvedValue({
    status: 200,
    headers: { get: () => "application/javascript" },
  });

  // registration waits for the window's load event; catch that handler and run it here so
  // it is not left attached for the next test
  const addEventListener = jest
    .spyOn(window, "addEventListener")
    .mockImplementation(() => {});

  jest.isolateModules(() => {
    require("../serviceWorkerRegistration").register({ onUpdate, onSuccess });
  });
  const onLoad = addEventListener.mock.calls.find(([type]) => type === "load")[1];

  addEventListener.mockRestore();
  onLoad();
  // let the fetch and register promises settle
  await new Promise((resolve) => setTimeout(resolve, 0));
  // a registration that silently never happened must not look like "nothing to announce"
  expect(navigator.serviceWorker.register).toHaveBeenCalledWith(
    "/react/service-worker.js",
  );
  expect(registration.onupdatefound).toEqual(expect.any(Function));

  return { registration, onUpdate, onSuccess };
};

// The worker finishes installing.
const finishInstall = (worker) => {
  worker.state = "installed";
  worker.onstatechange();
};

beforeEach(() => {
  process.env = { ...realEnv, NODE_ENV: "production", PUBLIC_URL: "/react" };
  jest.spyOn(console, "log").mockImplementation(() => {});
});

afterEach(() => {
  process.env = realEnv;
  jest.restoreAllMocks();
  delete navigator.serviceWorker;
  delete global.fetch;
});

describe("service worker registration", () => {
  it("announces an update that was already waiting when the page opened", async () => {
    const { registration, onUpdate, onSuccess } = await register({
      active: makeWorker("activated"),
      waiting: makeWorker("installed"),
    });

    expect(onUpdate).toHaveBeenCalledTimes(1);
    expect(onUpdate).toHaveBeenCalledWith(registration);
    expect(onSuccess).not.toHaveBeenCalled();
  });

  it("announces an update that was still downloading when the page opened", async () => {
    const installing = makeWorker("installing");
    const { onUpdate } = await register({ active: makeWorker("activated"), installing });

    expect(onUpdate).not.toHaveBeenCalled();
    finishInstall(installing);
    expect(onUpdate).toHaveBeenCalledTimes(1);
  });

  it("announces an update that arrives while the page is open", async () => {
    const { registration, onUpdate } = await register({ active: makeWorker("activated") });

    expect(onUpdate).not.toHaveBeenCalled();
    registration.installing = makeWorker("installing");
    registration.onupdatefound();
    finishInstall(registration.installing);
    expect(onUpdate).toHaveBeenCalledTimes(1);
  });

  it("says nothing when the page is up to date", async () => {
    const { onUpdate, onSuccess } = await register({ active: makeWorker("activated") });

    expect(onUpdate).not.toHaveBeenCalled();
    expect(onSuccess).not.toHaveBeenCalled();
  });

  // A first visit has no previous version, so there is nothing to update from.
  it("does not call a first install an update", async () => {
    const installing = makeWorker("installing");
    const { onUpdate, onSuccess } = await register({ installing });

    finishInstall(installing);
    expect(onUpdate).not.toHaveBeenCalled();
    expect(onSuccess).toHaveBeenCalledTimes(1);
  });

  // On a first visit the new worker is briefly "waiting" before it takes over.
  it("does not call a first install an update even if it is caught waiting", async () => {
    const { onUpdate, onSuccess } = await register({
      waiting: makeWorker("installed"),
    });

    expect(onUpdate).not.toHaveBeenCalled();
    expect(onSuccess).toHaveBeenCalledTimes(1);
  });

  // ...or has already taken over by the time the page hears that it installed.
  it("does not call a first install an update once it has become the active one", async () => {
    const installing = makeWorker("installing");
    const { registration, onUpdate, onSuccess } = await register({
      installing,
    });

    registration.active = installing;
    finishInstall(installing);
    expect(onUpdate).not.toHaveBeenCalled();
    expect(onSuccess).toHaveBeenCalledTimes(1);
  });

  // A page reloaded with shift held runs outside the current version, but an update waiting
  // behind that version is still an update.
  it("announces a waiting update to a page that is not running under the current version", async () => {
    const { onUpdate, onSuccess } = await register({
      active: makeWorker("activated"),
      controller: null,
      waiting: makeWorker("installed"),
    });

    expect(onUpdate).toHaveBeenCalledTimes(1);
    expect(onSuccess).not.toHaveBeenCalled();
  });

  it("announces a second update that replaces one already waiting", async () => {
    const { registration, onUpdate } = await register({
      active: makeWorker("activated"),
      waiting: makeWorker("installed"),
    });

    registration.installing = makeWorker("installing");
    registration.onupdatefound();
    finishInstall(registration.installing);
    expect(onUpdate).toHaveBeenCalledTimes(2);
  });

  it("says nothing when a download fails", async () => {
    const installing = makeWorker("installing");
    const { onUpdate, onSuccess } = await register({
      active: makeWorker("activated"),
      installing,
    });

    installing.state = "redundant";
    installing.onstatechange();
    expect(onUpdate).not.toHaveBeenCalled();
    expect(onSuccess).not.toHaveBeenCalled();
  });
});
