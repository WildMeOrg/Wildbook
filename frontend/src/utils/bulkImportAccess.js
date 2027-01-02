// Starting a bulk import takes the researcher or admin role (checked again by the server)
export function canStartBulkImport(roles) {
  return (
    Array.isArray(roles) &&
    (roles.includes("researcher") || roles.includes("admin"))
  );
}
