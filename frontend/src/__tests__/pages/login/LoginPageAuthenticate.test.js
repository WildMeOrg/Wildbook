import useLogin from "../../../models/auth/useLogin";
import React from "react";
import { fireEvent, screen } from "@testing-library/react";
import LoginPage from "../../../pages/Login";
import { renderWithProviders } from "../../../utils/utils";
import { useSiteSettings } from "../../../SiteSettingsContext";

jest.mock("../../../models/auth/useLogin");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));

test("enables sign-in only after the user accepts the terms", () => {
  const mockAuthenticate = jest.fn();
  useSiteSettings.mockReturnValue({
    data: {},
    isLoading: false,
    error: null,
  });
  useLogin.mockReturnValue({
    authenticate: mockAuthenticate,
    error: null,
    setError: jest.fn(),
    loading: false,
  });

  renderWithProviders(<LoginPage />);

  fireEvent.change(screen.getByPlaceholderText("Username"), {
    target: { value: "testuser" },
  });

  fireEvent.change(screen.getByPlaceholderText("Password"), {
    target: { value: "password123" },
  });

  const signIn = screen.getByRole("button", { name: /Sign In/i });
  expect(signIn).toBeDisabled();
  fireEvent.click(signIn);
  expect(mockAuthenticate).not.toHaveBeenCalled();

  fireEvent.click(screen.getByRole("checkbox"));
  expect(signIn).toBeEnabled();
  fireEvent.click(signIn);

  expect(mockAuthenticate).toHaveBeenCalledWith("testuser", "password123");
});
