import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest"
import { render, waitFor } from "@testing-library/react"
import { QueryClientProvider } from "@tanstack/react-query"
import { createTestQueryClient } from "@/test/utils"

// Every API call stays pending: these tests are about routing, not data.
vi.mock("@/services/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/services/api")>()
  const pending = () => new Promise(() => {})
  const stubs = Object.fromEntries(
    Object.entries(actual).map(([name, value]) => [name, typeof value === "function" ? vi.fn(pending) : value]),
  )
  return { ...stubs, api: actual.api }
})

function signInAs(role: "ADMIN" | "AGENT" | "CUSTOMER") {
  localStorage.setItem("token", "jwt")
  localStorage.setItem("user", JSON.stringify({
    token: "jwt",
    email: `${role.toLowerCase()}@x.com`,
    role,
    fullName: role,
    emailVerified: true,
    phoneVerified: true,
  }))
}

// AuthContext reads the stored session at import time, so App is re-imported per test.
async function visit(path: string) {
  vi.resetModules()
  window.history.pushState({}, "", path)
  const { default: App } = await import("./App")
  render(
    <QueryClientProvider client={createTestQueryClient()}>
      <App />
    </QueryClientProvider>,
  )
}

const pathname = () => window.location.pathname

describe("role-based route guards (SRS 13 access matrix)", { timeout: 15_000 }, () => {
  // The first import of App transforms every page and the chart library; do it once up front
  // so that cost is not charged to whichever test happens to run first.
  beforeAll(async () => {
    await import("./App")
  }, 60_000)

  beforeEach(() => localStorage.clear())

  it.each(["/admin/users", "/agent/claims", "/customer/policies"])(
    "sends anonymous visitors from %s to the login page",
    async (path) => {
      await visit(path)
      await waitFor(() => expect(pathname()).toBe("/login"))
    },
  )

  it.each([
    ["CUSTOMER", "/admin/users", "/customer/dashboard"],
    ["CUSTOMER", "/agent/claims", "/customer/dashboard"],
    ["CUSTOMER", "/admin/integration/dlq", "/customer/dashboard"],
    ["AGENT", "/admin/products", "/agent/dashboard"],
    ["AGENT", "/customer/claims/raise", "/agent/dashboard"],
    ["AGENT", "/admin/integration/dlq", "/agent/dashboard"],
    ["ADMIN", "/customer/policies", "/admin/dashboard"],
  ] as const)("a %s opening %s ends up on their own dashboard", async (role, path, expected) => {
    signInAs(role)
    await visit(path)
    await waitFor(() => expect(pathname()).toBe(expected))
  })

  it.each([
    ["ADMIN", "/admin/users"],
    ["ADMIN", "/admin/integration/dlq"],
    ["AGENT", "/agent/claims"],
    ["CUSTOMER", "/customer/policies"],
  ] as const)("a %s can open %s", async (role, path) => {
    signInAs(role)
    await visit(path)
    await new Promise((r) => setTimeout(r, 50))
    expect(pathname()).toBe(path)
  })

  it("keeps signed-in users off the login page", async () => {
    signInAs("AGENT")
    await visit("/login")
    await waitFor(() => expect(pathname()).toBe("/agent/dashboard"))
  })

  it("treats an unverified stored session as signed out", async () => {
    localStorage.setItem("token", "jwt")
    localStorage.setItem("user", JSON.stringify({
      token: "jwt",
      email: "customer@x.com",
      role: "CUSTOMER",
      emailVerified: false,
      phoneVerified: false,
    }))
    await visit("/customer/policies")
    await waitFor(() => expect(pathname()).toBe("/login"))
  })
})
