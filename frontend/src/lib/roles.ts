/** Landing page for a signed-in user of the given role. */
export const dashboardForRole = (role?: string) => {
  if (role === "ADMIN") return "/admin/dashboard"
  if (role === "AGENT") return "/agent/dashboard"
  return "/customer/dashboard"
}
