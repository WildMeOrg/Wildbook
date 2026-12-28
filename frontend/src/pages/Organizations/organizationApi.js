import axios from "axios";
import { useQuery } from "react-query";

const endpoint = "/api/v3/organizations/memberships";
export const membershipKey = "organizationMemberships";

class SessionChanged extends Error {}

export function denied(error) {
  return (
    error instanceof SessionChanged ||
    [401, 403].includes(error?.response?.status) ||
    error?.response?.data?.error === "sessionChanged"
  );
}

function checked({ data }, scope) {
  // An expired session may end with a successful HTTP redirect to the HTML login page.
  if (typeof data === "string") throw new SessionChanged();
  if (data?.success !== true || !data.actorId || !data.context)
    throw new Error("Invalid organization response");
  if (
    scope.actorId !== data.actorId ||
    (scope.context && scope.context !== data.context)
  )
    throw new SessionChanged();
  return data;
}

export function useMemberships(scope, params = {}, enabled = true) {
  return useQuery(
    [membershipKey, scope.actorId, scope.context, params],
    async ({ signal }) => {
      const data = checked(
        await axios.get(endpoint, { params, signal }),
        scope,
      );
      const rows = params.id
        ? data.members
        : params.q
          ? data.users
          : data.organizations;
      if (
        !Array.isArray(rows) ||
        (params.id && data.organization?.id !== params.id)
      )
        throw new Error("Invalid organization list");
      return data;
    },
    {
      enabled,
      retry: false,
      cacheTime: 0,
      onError: (error) => {
        if (denied(error)) scope.expire();
      },
    },
  );
}

export async function changeMembership(scope, action, organization, user) {
  const payload = {
    action,
    context: scope.context,
    actorId: scope.actorId,
    ...(action === "create" ? {} : { organizationId: organization.id }),
    name: organization.name,
    userId: user.id,
    username: user.username || "",
    orgAdmin: user.orgAdmin === true,
  };
  const result = checked(
    await axios.post(endpoint, payload, {
      timeout: 30000,
      headers: {
        "X-Requested-With": "XMLHttpRequest",
        "Content-Type": "application/json",
      },
    }),
    scope,
  );
  if (
    typeof result.changed !== "boolean" ||
    result.userId !== user.id ||
    !result.organization?.id ||
    (action !== "create" && result.organization.id !== organization.id)
  )
    throw new Error("Unconfirmed membership change");
  return result;
}
