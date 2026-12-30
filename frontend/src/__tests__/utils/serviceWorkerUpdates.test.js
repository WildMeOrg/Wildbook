/**
 * Issue #1759: a new Wildbook version used to take over open pages and reload them. Now the
 * only thing a waiting version does is raise this notice, in the real App.
 */
import React from "react";
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import Cookies from "js-cookie";
import { toast } from "react-toastify";
import App from "../../App";
import { announceUpdate } from "../../utils/serviceWorkerUpdates";
import en from "../../locale/en.json";
import fr from "../../locale/fr.json";

// setupTests.js replaces FormattedMessage with a stub that prints the message id; these
// tests are about the real translated text.
jest.mock("react-intl", () => jest.requireActual("react-intl"));

// Stands in for every page of the app; all it offers is a way to change language.
jest.mock("../../FrontDesk", () => {
  const MockFrontDesk = ({ setLocale }) => (
    <button onClick={() => setLocale("fr")}>switch to French</button>
  );

  return MockFrontDesk;
});

const NOTICE_ID = "wildbook-sw-update";
const switchToFrench = () => fireEvent.click(screen.getByText("switch to French"));

beforeEach(() => {
  Cookies.remove("wildbookLangCode");
});

afterEach(() => {
  act(() => toast.dismiss());
});

describe("update available notice", () => {
  it("is shown when an update is announced", async () => {
    render(<App />);
    act(() => announceUpdate());
    expect(await screen.findByText(en.APP_UPDATE_AVAILABLE)).toBeVisible();
  });

  // The update can be found before React has drawn anything.
  it("is shown even when announced before the app has rendered", async () => {
    announceUpdate();
    render(<App />);
    expect(await screen.findByText(en.APP_UPDATE_AVAILABLE)).toBeVisible();
  });

  it("is shown once when the same update is announced twice", async () => {
    render(<App />);
    act(() => {
      announceUpdate();
      announceUpdate();
    });
    expect(await screen.findAllByText(en.APP_UPDATE_AVAILABLE)).toHaveLength(1);
  });

  // The update stays pending for as long as the tabs stay open, so the notice must too.
  // A toast that times out closes when its countdown bar finishes animating.
  it("does not time out", async () => {
    render(<App />);
    act(() => announceUpdate());
    await screen.findByText(en.APP_UPDATE_AVAILABLE);
    const notice = document.getElementById(NOTICE_ID);

    fireEvent.animationEnd(notice.querySelector('[role="progressbar"]'));
    fireEvent.animationEnd(notice);
    expect(screen.getByText(en.APP_UPDATE_AVAILABLE)).toBeVisible();
    expect(notice).toHaveAttribute("data-in", "true");
  });

  it("follows a change of language while it is open", async () => {
    render(<App />);
    act(() => announceUpdate());
    await screen.findByText(en.APP_UPDATE_AVAILABLE);
    switchToFrench();
    expect(await screen.findByText(fr.APP_UPDATE_AVAILABLE)).toBeVisible();
    expect(screen.queryByText(en.APP_UPDATE_AVAILABLE)).toBeNull();
  });

  // It used to come back every time the language changed.
  it("stays closed after a change of language once the user has closed it", async () => {
    render(<App />);
    act(() => announceUpdate());
    fireEvent.click(await screen.findByText(en.APP_UPDATE_AVAILABLE));
    // the toast leaves once its closing animation ends, which jsdom never plays
    fireEvent.animationEnd(document.getElementById(NOTICE_ID));
    await waitFor(() =>
      expect(screen.queryByText(en.APP_UPDATE_AVAILABLE)).toBeNull(),
    );
    switchToFrench();
    expect(screen.queryByText(fr.APP_UPDATE_AVAILABLE)).toBeNull();
    expect(screen.queryByText(en.APP_UPDATE_AVAILABLE)).toBeNull();
  });
});
