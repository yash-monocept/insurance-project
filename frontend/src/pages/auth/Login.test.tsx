import { beforeEach, describe, expect, it, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { MemoryRouter, Route, Routes } from "react-router-dom"
import Login from "./Login"

const auth = vi.hoisted(() => ({
  login: vi.fn(),
  verifyAccount: vi.fn(),
  sendAccountOtp: vi.fn(),
}))
const toastSpy = vi.hoisted(() => vi.fn())

vi.mock("@/context/AuthContext", () => ({ useAuth: () => auth }))
vi.mock("@/components/ui/use-toast", () => ({ useToast: () => ({ toast: toastSpy }) }))

const verifiedSession = {
  token: "jwt-token",
  tokenType: "Bearer",
  email: "alice@example.com",
  mobileNumber: "9876543210",
  role: "CUSTOMER",
  fullName: "Alice",
  emailVerified: true,
  phoneVerified: true,
  expiryTime: Date.now() + 60_000,
}

function renderLogin() {
  return render(
    <MemoryRouter
      initialEntries={["/login"]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/login" element={<Login />} />
        <Route path="/customer/dashboard" element={<p>Customer dashboard</p>} />
        <Route path="/admin/dashboard" element={<p>Admin dashboard</p>} />
      </Routes>
    </MemoryRouter>,
  )
}

async function signIn(identifier: string, password = "Secret@123") {
  const user = userEvent.setup()
  await user.type(screen.getByLabelText("Email or mobile number"), identifier)
  await user.type(screen.getByLabelText("Password"), password)
  await user.click(screen.getByRole("button", { name: "Sign in" }))
  return user
}

describe("Login", () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it("signs in with an email address and opens the role dashboard", async () => {
    auth.login.mockResolvedValue(verifiedSession)
    renderLogin()

    await signIn("alice@example.com")

    await waitFor(() =>
      expect(auth.login).toHaveBeenCalledWith("alice@example.com", "Secret@123"),
    )
    expect(await screen.findByText("Customer dashboard")).toBeInTheDocument()
  })

  it("signs in with a mobile number as the identifier", async () => {
    auth.login.mockResolvedValue(verifiedSession)
    renderLogin()

    await signIn("9876543210")

    await waitFor(() => expect(auth.login).toHaveBeenCalledWith("9876543210", "Secret@123"))
    expect(await screen.findByText("Customer dashboard")).toBeInTheDocument()
  })

  it("rejects an invalid identifier before calling the API", async () => {
    renderLogin()

    await signIn("not-an-email")

    expect(await screen.findByText("Enter a valid email or mobile number")).toBeInTheDocument()
    expect(auth.login).not.toHaveBeenCalled()
  })

  it("shows the verification step when the account is not verified and offers no skip", async () => {
    auth.login.mockRejectedValue({
      response: {
        status: 403,
        data: {
          errorType: "ACCOUNT_NOT_VERIFIED",
          message: "We sent a 6-digit code to your email and mobile number.",
        },
      },
    })
    renderLogin()

    await signIn("alice@example.com")

    expect(await screen.findByText("Verify your account")).toBeInTheDocument()
    expect(screen.queryByText(/skip for now/i)).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: /skip/i })).not.toBeInTheDocument()
  })

  it("verifies an unverified account and only then signs the user in", async () => {
    auth.login.mockRejectedValue({
      response: {
        status: 403,
        data: {
          errorType: "ACCOUNT_NOT_VERIFIED",
          message: "We sent a 6-digit code to your email and mobile number.",
        },
      },
    })
    auth.verifyAccount.mockResolvedValue(verifiedSession)
    renderLogin()

    const user = await signIn("alice@example.com")
    await user.type(await screen.findByLabelText("Verification code"), "123456")
    await user.click(screen.getByRole("button", { name: "Verify & sign in" }))

    await waitFor(() =>
      expect(auth.verifyAccount).toHaveBeenCalledWith("alice@example.com", "Secret@123", "123456"),
    )
    expect(await screen.findByText("Customer dashboard")).toBeInTheDocument()
  })

  it("keeps resend disabled during the cooldown so codes are not spammed", async () => {
    auth.login.mockRejectedValue({
      response: {
        status: 403,
        data: { errorType: "ACCOUNT_NOT_VERIFIED", message: "Verify your account" },
      },
    })
    renderLogin()

    await signIn("9876543210")

    expect(await screen.findByRole("button", { name: /Resend in \d+s/ })).toBeDisabled()
    expect(auth.sendAccountOtp).not.toHaveBeenCalled()
  })

  it("shows an error toast for credentials that are simply wrong", async () => {
    auth.login.mockRejectedValue({
      response: { status: 401, data: { message: "Invalid email or password" } },
    })
    renderLogin()

    await signIn("alice@example.com", "wrong")

    await waitFor(() =>
      expect(toastSpy).toHaveBeenCalledWith(
        expect.objectContaining({ variant: "destructive", title: "Login failed" }),
      ),
    )
    expect(screen.queryByText("Verify your account")).not.toBeInTheDocument()
  })
})
