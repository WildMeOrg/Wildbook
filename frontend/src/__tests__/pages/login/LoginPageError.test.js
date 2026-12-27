import React from "react";
import { fireEvent, screen } from "@testing-library/react";
import LoginPage from "../../../pages/Login";
import useLogin from "../../../models/auth/useLogin";
import { renderWithProviders } from "../../../utils/utils";
import { useSiteSettings } from "../../../SiteSettingsContext";

jest.mock("../../../models/auth/useLogin");
jest.mock("../../../SiteSettingsContext", () => ({
  useSiteSettings: jest.fn(),
}));

describe("LoginPage Tests", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useSiteSettings.mockReturnValue({
      data: {},
      isLoading: false,
      error: null,
    });
    mockSetError = jest.fn();
    mockAuthenticate = jest.fn();
    useLogin.mockReturnValue({
      authenticate: mockAuthenticate,
      error: null,
      setError: mockSetError,
      loading: false,
    });
  });

  let mockAuthenticate;
  let mockSetError;

  test("cannot submit an empty username and password", () => {
    renderWithProviders(<LoginPage />);

    fireEvent.click(screen.getByRole("checkbox"));
    expect(screen.getByRole("button", { name: /sign in/i })).toBeDisabled();

    fireEvent.click(screen.getByRole("button", { name: /sign in/i }));

    expect(mockAuthenticate).not.toHaveBeenCalled();
  });

  test("clears the prior error and submits the supplied credentials", () => {
    renderWithProviders(<LoginPage />);

    const usernameInput = screen.getByPlaceholderText("Username");
    const passwordInput = screen.getByPlaceholderText("Password");

    fireEvent.change(usernameInput, { target: { value: "wrongUser" } });
    fireEvent.change(passwordInput, { target: { value: "wrongPass" } });
    fireEvent.click(screen.getByRole("checkbox"));
    fireEvent.click(screen.getByRole("button", { name: /sign in/i }));

    expect(mockSetError).toHaveBeenCalledWith(null);
    expect(mockAuthenticate).toHaveBeenCalledWith("wrongUser", "wrongPass");
  });
});
