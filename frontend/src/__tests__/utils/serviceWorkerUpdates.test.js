/**
 * Issue #1759: a new Wildbook version used to take over open pages and reload them. Now the
 * only thing a waiting version does is raise this notice.
 */
import React from "react";
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { IntlProvider } from "react-intl";
import { ToastContainer, toast } from "react-toastify";
import { announceUpdate } from "../../utils/serviceWorkerUpdates";

// setupTests.js replaces FormattedMessage with a stub that prints the message id; these
// tests are about the real translated text.
jest.mock("react-intl", () => jest.requireActual("react-intl"));

const messages = {
  en: { APP_UPDATE_AVAILABLE: "A new version is available." },
  fr: { APP_UPDATE_AVAILABLE: "Une nouvelle version est disponible." },
};

// The part of App.jsx that matters here: the toast container inside the language provider.
const Page = ({ locale = "en" }) => (
  <IntlProvider locale={locale} messages={messages[locale]}>
    <ToastContainer />
  </IntlProvider>
);

afterEach(() => {
  act(() => toast.dismiss());
});

describe("announceUpdate", () => {
  it("shows the notice", async () => {
    render(<Page />);
    act(() => announceUpdate());
    expect(await screen.findByText(messages.en.APP_UPDATE_AVAILABLE))
      .toBeInTheDocument();
  });

  // The update can be found before React has drawn anything.
  it("shows the notice even when announced before the page has rendered", async () => {
    announceUpdate();
    render(<Page />);
    expect(await screen.findByText(messages.en.APP_UPDATE_AVAILABLE))
      .toBeInTheDocument();
  });

  it("shows one notice when the same update is announced twice", async () => {
    render(<Page />);
    act(() => {
      announceUpdate();
      announceUpdate();
    });
    expect(
      await screen.findAllByText(messages.en.APP_UPDATE_AVAILABLE),
    ).toHaveLength(1);
  });

  // The update stays pending for as long as the tabs stay open, so the notice must too.
  // A toast that times out closes when its countdown bar finishes animating.
  it("does not time out", async () => {
    render(<Page />);
    act(() => announceUpdate());
    await screen.findByText(messages.en.APP_UPDATE_AVAILABLE);
    const toastElement = document.getElementById("wildbook-sw-update");

    fireEvent.animationEnd(toastElement.querySelector('[role="progressbar"]'));
    fireEvent.animationEnd(toastElement);
    expect(screen.getByText(messages.en.APP_UPDATE_AVAILABLE)).toBeVisible();
    expect(toastElement).toHaveAttribute("data-in", "true");
  });

  it("follows a change of language while it is open", async () => {
    const { rerender } = render(<Page />);

    act(() => announceUpdate());
    await screen.findByText(messages.en.APP_UPDATE_AVAILABLE);
    rerender(<Page locale="fr" />);
    expect(await screen.findByText(messages.fr.APP_UPDATE_AVAILABLE))
      .toBeInTheDocument();
    expect(screen.queryByText(messages.en.APP_UPDATE_AVAILABLE)).toBeNull();
  });

  // It used to come back every time the language changed.
  it("stays closed after a change of language once dismissed", async () => {
    const { rerender } = render(<Page />);

    act(() => announceUpdate());
    await screen.findByText(messages.en.APP_UPDATE_AVAILABLE);
    act(() => toast.dismiss("wildbook-sw-update"));
    // the toast leaves once its closing animation ends, which jsdom never plays
    fireEvent.animationEnd(document.getElementById("wildbook-sw-update"));
    await waitFor(() =>
      expect(screen.queryByText(messages.en.APP_UPDATE_AVAILABLE)).toBeNull(),
    );
    rerender(<Page locale="fr" />);
    expect(screen.queryByText(messages.fr.APP_UPDATE_AVAILABLE)).toBeNull();
    expect(screen.queryByText(messages.en.APP_UPDATE_AVAILABLE)).toBeNull();
  });
});
