import React, { lazy, Suspense } from "react";

import { Routes, Route } from "react-router-dom";
import NotFound from "./pages/errorPages/NotFound";
import AuthenticatedAppHeader from "./components/AuthenticatedAppHeader";
import Footer from "./components/Footer";
import LoadingScreen from "./components/LoadingScreen";
import useGetMe from "./models/auth/users/useGetMe";
const HowToPhotograph = lazy(() => import("./pages/HowToPhotograph"));
const AboutUs = lazy(() => import("./pages/AboutUs"));

// Lazy load pages
const Login = lazy(() => import("./pages/Login"));
const Home = lazy(() => import("./pages/Home"));
const EncounterSearch = lazy(
  () => import("./pages/SearchPages/EncounterSearch"),
);
const AdminLogs = lazy(() => import("./pages/AdminLogs"));
const ReportEncounter = lazy(
  () => import("./pages/ReportsAndManagamentPages/ReportEncounter"),
);
const ReportConfirm = lazy(
  () => import("./pages/ReportsAndManagamentPages/ReportConfirm"),
);
const ProjectList = lazy(() => import("./pages/ProjectList"));
const Organizations = lazy(() => import("./pages/Organizations/Organizations"));
const Forbidden = lazy(() => import("./pages/errorPages/Forbidden"));
const ManualAnnotation = lazy(() => import("./pages/ManualAnnotation"));
const EditAnnotation = lazy(() => import("./pages/EditAnnotation"));

const BulkImport = lazy(() => import("./pages/BulkImport/BulkImport"));
const BulkImportTask = lazy(() => import("./pages/BulkImport/BulkImportTask"));
const MatchResults = lazy(
  () => import("./pages/MatchResultsPage/MatchResults"),
);

const Encounter = lazy(() => import("./pages/Encounter/Encounter"));
const Citation = lazy(() => import("./pages/Citation"));
const ApiAccessPage = lazy(() => import("./pages/ApiAccess/ApiAccessPage"));
const PoliciesAndData = lazy(
  () => import("./pages/PoliciesAndData/PoliciesAndData"),
);

export default function AuthenticatedSwitch({
  showclassicsubmit,
  showClassicEncounterSearch,
  showHowToPhotograph,
  siteSettingsLoading,
}) {
  const { data, isLoading, isError, isRefetchError, errorStatusCode } =
    useGetMe();
  const siteAdmin = !!data?.id && data?.canManageOrganizations === true;
  const canManageOrganizations = siteAdmin && !isLoading && !isError;
  // A network outage during a write must not erase its confirmation or warning.
  // Keep only this admin's editor state, and pause edits until access is verified.
  const paused =
    siteAdmin &&
    isRefetchError &&
    (!errorStatusCode ||
      [408, 429].includes(errorStatusCode) ||
      errorStatusCode >= 500);
  const username = data?.username;
  const avatar =
    data?.imageURL || `${process.env.PUBLIC_URL}/images/Avatar.png`;
  const [header, setHeader] = React.useState(true);

  return (
    <div className="d-flex flex-column min-vh-100">
      {/* Header */}
      <div
        id="header"
        className="position-fixed top-0 mx-auto w-100"
        style={{
          zIndex: "100",
          height: "50px",
          backgroundColor: "#303336",
        }}
      >
        <AuthenticatedAppHeader
          username={username}
          canManageOrganizations={canManageOrganizations}
          avatar={avatar}
          showclassicsubmit={showclassicsubmit}
          showClassicEncounterSearch={showClassicEncounterSearch}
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
            <Route path="/match-results" element={<MatchResults />} />
            <Route path="/citation" element={<Citation />} />
            <Route path="/policies-and-data" element={<PoliciesAndData />} />
            <Route
              path="/how-to-photograph"
              element={
                siteSettingsLoading ? (
                  <LoadingScreen />
                ) : showHowToPhotograph ? (
                  <HowToPhotograph />
                ) : (
                  <NotFound setHeader={setHeader} />
                )
              }
            />

            <Route path="/about-us" element={<AboutUs />} />
            <Route path="/projects/overview" element={<ProjectList />} />
            <Route path="/home" element={<Home />} />
            <Route
              path="/report"
              element={<ReportEncounter currentUser={data} />}
            />
            <Route path="/reportConfirm" element={<ReportConfirm />} />
            <Route path="/encounter" element={<Encounter />} />

            <Route path="/encounter-search" element={<EncounterSearch />} />
            <Route path="/admin/logs" element={<AdminLogs />} />
            <Route path="/manual-annotation" element={<ManualAnnotation />} />
            <Route path="/edit-annotation" element={<EditAnnotation />} />
            <Route path="/bulk-import" element={<BulkImport />} />
            <Route
              path="/admin/organizations"
              caseSensitive
              element={
                isLoading ? (
                  <LoadingScreen />
                ) : canManageOrganizations || paused ? (
                  <Organizations
                    key={data.id}
                    actorId={data.id}
                    paused={paused}
                  />
                ) : (
                  <Forbidden />
                )
              }
            />
            <Route path="/bulk-import-task" element={<BulkImportTask />} />
            <Route path="/api-access" element={<ApiAccessPage />} />
            <Route path="/login" element={<Login />} />
            <Route path="/" element={<Home />} />
            <Route path="*" element={<NotFound setHeader={setHeader} />} />
          </Routes>
        </Suspense>
      </div>

      <Footer />
    </div>
  );
}
