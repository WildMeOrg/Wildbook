import React, { lazy, Suspense } from "react";
import { Routes, Route, Navigate, useLocation } from "react-router-dom";
import Footer from "./components/Footer";
import LoadingScreen from "./components/LoadingScreen";
import UnAuthenticatedAppHeader from "./components/UnAuthenticatedAppHeader";
import EncounterPageViewOnly from "./pages/Encounter/EncounterPageViewOnly";
const PoliciesAndData = lazy(
  () => import("./pages/PoliciesAndData/PoliciesAndData"),
);
const HowToPhotograph = lazy(() => import("./pages/HowToPhotograph"));
const AboutUs = lazy(() => import("./pages/AboutUs"));

// Lazy load pages
const Login = lazy(() => import("./pages/Login"));
const Unauthorized = lazy(() => import("./pages/errorPages/Unauthorized"));
const Individual = lazy(() => import("./pages/Individual/Individual"));
const ReportEncounter = lazy(
  () => import("./pages/ReportsAndManagamentPages/ReportEncounter"),
);
const ReportConfirm = lazy(
  () => import("./pages/ReportsAndManagamentPages/ReportConfirm"),
);

export default function UnAuthenticatedSwitch({
  showclassicsubmit,
  showHowToPhotograph,
  siteSettingsLoading,
}) {
  const [header, setHeader] = React.useState(true);
  const location = useLocation();

  const redirParam = encodeURIComponent(
    `${location.pathname}${location.search}${location.hash}`,
  );

  return (
    <div className="d-flex flex-column min-vh-100">
      {/* Header */}
      <div
        id="header"
        className="position-fixed top-0 w-100"
        style={{
          zIndex: "100",
          height: "50px",
          backgroundColor: "#303336",
        }}
      >
        <UnAuthenticatedAppHeader
          showclassicsubmit={showclassicsubmit}
          showHowToPhotograph={showHowToPhotograph}
        />
      </div>

      {/* Main Content */}
      <div
        id="main-content"
        className="flex-grow-1 d-flex justify-content-center"
        style={{
          boxSizing: "border-box",
          overflow: "hidden",
          paddingTop: header ? "48px" : "0",
        }}
      >
        <Suspense fallback={<div>Loading...</div>}>
          <Routes>
            <Route
              path="/home"
              element={<Unauthorized setHeader={setHeader} />}
            />
            <Route path="/encounter" element={<EncounterPageViewOnly />} />
            <Route path="/policies-and-data" element={<PoliciesAndData />} />
            <Route path="/about-us" element={<AboutUs />} />
            <Route
              path="/how-to-photograph"
              element={
                siteSettingsLoading ? (
                  <LoadingScreen />
                ) : showHowToPhotograph ? (
                  <HowToPhotograph />
                ) : (
                  <Navigate to={`/login?redirect=${redirParam}`} />
                )
              }
            />

            <Route path="/individual" element={<Individual />} />
            <Route path="/individuals" element={<Individual />} />
            <Route path="/report" element={<ReportEncounter />} />
            <Route path="/reportConfirm" element={<ReportConfirm />} />
            <Route path="/login" element={<Login />} />
            <Route path="/" element={<Login />} />
            <Route
              path="*"
              element={<Navigate to={`/login?redirect=${redirParam}`} />}
            />
          </Routes>
        </Suspense>
      </div>

      <Footer />
    </div>
  );
}
