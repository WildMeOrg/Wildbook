/* eslint-disable react/display-name */
import React from "react";
import { render, screen, fireEvent } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import "@testing-library/jest-dom";
import GalleryView from "../../../pages/SearchPages/searchResultTabs/GalleryView";

jest.mock("swiper/css", () => ({}), { virtual: true });
jest.mock("swiper/css/navigation", () => ({}), { virtual: true });
jest.mock("swiper/css/thumbs", () => ({}), { virtual: true });
jest.mock("swiper/css/zoom", () => ({}), { virtual: true });

jest.mock("react-intl", () => ({
  FormattedMessage: ({ defaultMessage, id }) => (
    <span>{defaultMessage ?? id}</span>
  ),
  useIntl: () => ({
    formatMessage: ({ defaultMessage, id }) => defaultMessage ?? id,
  }),
}));

jest.mock("mobx-react-lite", () => ({
  observer: (Comp) => Comp,
}));

jest.mock("../../../components/MainButton", () => {
  return ({ children, onClick, disabled, style }) => (
    <button
      style={style}
      disabled={disabled}
      onClick={onClick}
      data-testid="main-btn"
    >
      {children}
    </button>
  );
});

jest.mock("../../../components/FullScreenLoader", () => () => (
  <div data-testid="loader">Loading</div>
));

const modalSpy = jest.fn();
jest.mock(
  "../../../pages/SearchPages/searchResultTabs/ImageGalleryModal",
  () => (props) => {
    const modalSpy = jest.fn();
    modalSpy(props);
    return props.open ? <div data-testid="modal-open" /> : null;
  },
);

const ThemeColorContext = React.createContext({
  primaryColors: { primary500: "#123456" },
});
jest.mock("../../../ThemeColorProvider", () => {
  const React = require("react");
  const ThemeColorContext = React.createContext({
    primaryColors: { primary500: "#123456" },
  });
  return ThemeColorContext;
});

function makeStore(overrides = {}) {
  const store = {
    loadingAll: false,
    currentPage: 0,
    pageSize: 2,
    previousPageItems: {},

    start: 0,
    assetOffset: 0,
    galleryExhausted: false,
    setStart: jest.fn(function (n) {
      this.start = n;
    }),
    setAssetOffset: jest.fn(function (n) {
      this.assetOffset = n;
    }),
    setGalleryExhausted: jest.fn(function (v) {
      this.galleryExhausted = v;
    }),
    setGalleryLoading: jest.fn(),
    setLoadingAll: jest.fn(),

    currentPageItems: [],
    setCurrentPageItems: jest.fn(function (items) {
      this.currentPageItems = items;
    }),

    setCurrentPage: jest.fn(function (n) {
      this.currentPage = n;
    }),

    setPreviousPageItems: jest.fn(
      function (page, items, start, assetOffset, galleryExhausted) {
        this.previousPageItems[page] = {
          items,
          start,
          assetOffset,
          galleryExhausted,
        };
      },
    ),

    resetGallery: jest.fn(),

    imageModalStore: {
      selectedImageIndex: 0,
      setSelectedImageIndex: jest.fn(function (i) {
        this.selectedImageIndex = i;
      }),
      selectedAnnotationId: null,
      setSelectedAnnotationId: jest.fn(function (id) {
        this.selectedAnnotationId = id;
      }),
    },

    ...overrides,
  };

  return store;
}

function renderWithProviders(ui) {
  return render(
    <ThemeColorContext.Provider
      value={{ primaryColors: { primary500: "#123456" } }}
    >
      {ui}
    </ThemeColorContext.Provider>,
  );
}

function loadImage(imgEl, { naturalWidth = 1000, naturalHeight = 500 } = {}) {
  Object.defineProperty(imgEl, "naturalWidth", {
    value: naturalWidth,
    configurable: true,
  });
  Object.defineProperty(imgEl, "naturalHeight", {
    value: naturalHeight,
    configurable: true,
  });
  Object.defineProperty(imgEl, "clientWidth", {
    value: 300,
    configurable: true,
  });
  Object.defineProperty(imgEl, "clientHeight", {
    value: 200,
    configurable: true,
  });
  fireEvent.load(imgEl);
}

describe("GalleryView", () => {
  beforeEach(() => {
    modalSpy.mockClear();
  });

  test("calls resetGallery on mount and unmount, and calls pg once on mount", () => {
    const store = makeStore();
    const pg = jest.fn();

    const { unmount } = renderWithProviders(
      <GalleryView store={store} pg={pg} />,
    );

    expect(store.resetGallery).toHaveBeenCalledTimes(1);
    expect(pg).toHaveBeenCalledTimes(1);

    unmount();
    expect(store.resetGallery).toHaveBeenCalledTimes(2);
  });

  test("shows loader when loadingAll is true", () => {
    const store = makeStore({ loadingAll: true });
    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    expect(screen.getByTestId("loader")).toBeInTheDocument();
  });

  test('renders "No images" when currentPageItems is empty', () => {
    const store = makeStore({ currentPageItems: [] });
    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    expect(screen.getByText(/No images/i)).toBeInTheDocument();
  });

  test("renders images and opens modal on image click, passing correct index", () => {
    const assets = [
      { __k: "a1", id: "1", url: "http://x/1.jpg", annotations: [] },
      { __k: "a2", id: "2", url: "http://x/2.jpg", annotations: [] },
    ];
    const store = makeStore({ currentPageItems: assets, pageSize: 2 });

    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    const imgs = screen.getAllByRole("img");
    expect(imgs).toHaveLength(2);

    fireEvent.click(imgs[1]);

    expect(store.imageModalStore.setSelectedImageIndex).toHaveBeenCalledWith(1);
    expect(screen.getByTestId("modal-open")).toBeInTheDocument();
  });

  test("previous button is disabled on first page; next disabled if fewer than pageSize items", () => {
    const store = makeStore({
      currentPage: 0,
      pageSize: 3,
      currentPageItems: [{ __k: "a1", url: "#", annotations: [] }],
    });

    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    const buttons = screen.getAllByTestId("main-btn");
    const prev = buttons[0];
    const next = buttons[1];

    expect(prev).toBeDisabled();
    expect(next).toBeDisabled();
  });

  test("clicking next caches current page and calls pg when next page not cached", async () => {
    const items = [
      { __k: "a1", url: "#", annotations: [] },
      { __k: "a2", url: "#", annotations: [] },
    ];
    const store = makeStore({
      currentPage: 0,
      pageSize: 2,
      start: 5,
      assetOffset: 1,
      currentPageItems: items.slice(),
    });
    const pg = jest.fn().mockResolvedValue(true);

    renderWithProviders(<GalleryView store={store} pg={pg} />);
    pg.mockClear();
    const next = screen.getAllByTestId("main-btn")[1];
    await userEvent.setup().click(next);

    expect(store.setPreviousPageItems).toHaveBeenCalledWith(
      0,
      items,
      5,
      1,
      false,
    );

    expect(pg).toHaveBeenCalledTimes(1);

    expect(store.setCurrentPage).toHaveBeenCalledWith(1);
  });

  test("clicking next does not advance the page when pg reports no more results", async () => {
    const store = makeStore({
      currentPage: 0,
      pageSize: 2,
      currentPageItems: [
        { __k: "a1", url: "#", annotations: [] },
        { __k: "a2", url: "#", annotations: [] },
      ],
    });
    const pg = jest.fn().mockResolvedValue(false);

    renderWithProviders(<GalleryView store={store} pg={pg} />);
    pg.mockClear();
    await userEvent.setup().click(screen.getAllByTestId("main-btn")[1]);

    expect(pg).toHaveBeenCalledTimes(1);
    expect(store.setCurrentPage).not.toHaveBeenCalled();
  });

  test.each([
    ["previous", 0, 0],
    ["next", 1, 2],
  ])(
    "restores the %s cached page and its search position",
    (_, buttonIndex, page) => {
      const cached = {
        items: [{ __k: "cached", url: "#", annotations: [] }],
        start: 12,
        assetOffset: 3,
        galleryExhausted: true,
      };
      const store = makeStore({
        currentPage: 1,
        currentPageItems: [{ __k: "current", url: "#", annotations: [] }],
        previousPageItems: { [page]: cached },
      });
      const pg = jest.fn();
      renderWithProviders(<GalleryView store={store} pg={pg} />);
      pg.mockClear();

      fireEvent.click(screen.getAllByTestId("main-btn")[buttonIndex]);

      expect(pg).not.toHaveBeenCalled();
      expect(store.currentPage).toBe(page);
      expect(store.currentPageItems).toEqual(cached.items);
      expect(store.start).toBe(cached.start);
      expect(store.assetOffset).toBe(cached.assetOffset);
      expect(store.galleryExhausted).toBe(cached.galleryExhausted);
    },
  );

  test("renders annotation rectangles and selects annotation on click", () => {
    const asset = {
      __k: "a1",
      id: "1",
      url: "http://x/1.jpg",
      annotations: [
        {
          id: "ann1",
          isTrivial: false,
          boundingBox: [10, 20, 100, 50],
          theta: 0.1,
          encounterId: "enc1",
          viewpoint: "L",
          iaClass: "whale",
        },
        { id: "trivial", isTrivial: true, boundingBox: [0, 0, 10, 10] },
        { id: "noBox", isTrivial: false },
      ],
    };

    const store = makeStore({
      currentPageItems: [asset],
      pageSize: 1,
    });

    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    const img = screen.getByRole("img");
    loadImage(img, { naturalWidth: 1000, naturalHeight: 500 });

    const rect = screen
      .getByRole("img")
      .parentElement.querySelector(
        "div[style*='position: absolute'], .position-absolute",
      );
    expect(rect).toBeInTheDocument();

    fireEvent.click(rect);
    expect(store.imageModalStore.setSelectedAnnotationId).toHaveBeenCalledWith(
      "ann1",
    );
  });

  test("shows date, filename and location in a caption strip under the image", () => {
    const name = "2024-06-01_whale_left_flank_very_long_name.jpg";
    const store = makeStore({
      currentPageItems: [
        {
          __k: "a1",
          url: "#",
          annotations: [],
          userFilename: name,
          date: "2000-02-07",
          locationId: "Western Australia",
        },
      ],
    });

    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    const strip = screen.getByTestId("gallery-caption-0");
    const imageBox = screen.getByTestId("gallery-image-box-0");
    // issue #1799: under the image box, not overlaid on it
    expect(imageBox).toContainElement(screen.getByRole("img"));
    expect(imageBox).not.toContainElement(strip);
    expect(strip.parentElement).toBe(screen.getByTestId("gallery-tile-0"));
    expect(strip.previousElementSibling).toBe(imageBox);
    expect(strip.style.position).toBe("");
    expect(strip.style.pointerEvents).toBe("");
    expect(screen.getByTestId("gallery-caption-0-filename")).toHaveTextContent(
      name,
    );
    expect(screen.getByTestId("gallery-caption-0-filename")).toHaveAttribute(
      "title",
      name,
    );
    expect(screen.getByTestId("gallery-caption-0-date")).toHaveTextContent(
      "2000-02-07",
    );
    expect(screen.getByTestId("gallery-caption-0-location")).toHaveTextContent(
      "Western Australia",
    );
  });

  test("reserves the thumbnail box before the image loads so the caption keeps its width", () => {
    const store = makeStore({
      currentPageItems: [
        {
          __k: "a1",
          url: "#",
          annotations: [],
          userFilename: "a.jpg",
          width: 1000,
          height: 500,
        },
        {
          __k: "a2",
          url: "#",
          annotations: [],
          userFilename: "b.jpg",
          width: 100,
          height: 1000,
        },
        { __k: "a3", url: "#", annotations: [], userFilename: "c.jpg" },
      ],
    });

    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    // 1000x500 at 200px tall would be 400px wide, capped at 300
    expect(screen.getByTestId("gallery-image-box-0")).toHaveStyle({
      width: "300px",
      height: "200px",
    });
    // 100x1000 at 200px tall -> 20px wide
    expect(screen.getByTestId("gallery-image-box-1")).toHaveStyle({
      width: "20px",
      height: "200px",
    });
    // no stored size -> square fallback
    expect(screen.getByTestId("gallery-image-box-2")).toHaveStyle({
      width: "200px",
      height: "200px",
    });
  });

  test("renders no caption when the asset has no date, filename or location", () => {
    const store = makeStore({
      currentPageItems: [{ __k: "a1", url: "#", annotations: [] }],
    });

    renderWithProviders(<GalleryView store={store} pg={jest.fn()} />);

    expect(screen.getByRole("img")).toBeInTheDocument();
    expect(screen.queryByTestId("gallery-caption-0")).toBeNull();
  });

  test("resets selectedImageIndex to 0 when page items change", () => {
    const store = makeStore({
      currentPageItems: [],
    });

    const { rerender } = renderWithProviders(
      <GalleryView store={store} pg={jest.fn()} />,
    );

    store.currentPageItems = [{ __k: "x1", url: "#", annotations: [] }];
    rerender(
      <ThemeColorContext.Provider
        value={{ primaryColors: { primary500: "#123456" } }}
      >
        <GalleryView store={store} pg={jest.fn()} />
      </ThemeColorContext.Provider>,
    );

    expect(store.imageModalStore.setSelectedImageIndex).toHaveBeenCalledWith(0);
  });
});
