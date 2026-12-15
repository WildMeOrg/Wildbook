import React from "react";
import ReactDOM from "react-dom/client";
import "./index.css";
import App from "./App";
import * as serviceWorkerRegistration from "./serviceWorkerRegistration";
import { announceUpdate } from "./utils/serviceWorkerUpdates";
import reportWebVitals from "./reportWebVitals";

const root = ReactDOM.createRoot(document.getElementById("root"));
root.render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);

// A new version is announced, never taken live under an open page, and nothing here reloads
// the page (issue #1759). See utils/serviceWorkerUpdates.js.
serviceWorkerRegistration.register({
  onUpdate: announceUpdate,
  onSuccess: () => {
    console.log("Wildbook is ready for offline use.");
  },
});

// If you want to start measuring performance in your app, pass a function
// to log results (for example: reportWebVitals(console.log))
// or send to an analytics endpoint. Learn more: https://bit.ly/CRA-vitals
reportWebVitals();
