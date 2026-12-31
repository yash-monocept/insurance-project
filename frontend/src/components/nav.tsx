export interface NavItem {
  title: string
  href: string
  icon?: string
  badge?: string
  items?: NavItem[]
}

export const navItems = (role: string): NavItem[] => {
  const customerItems: NavItem[] = [
    { title: "Dashboard", href: "/customer/dashboard", icon: "Dashboard" },
    { title: "Browse Insurance", href: "/customer/browse", icon: "Shield" },
    { title: "My Policies", href: "/customer/policies", icon: "FileText" },
    { title: "Payments", href: "/customer/payments", icon: "CreditCard" },
    { title: "Raise Claim", href: "/customer/claims/raise", icon: "FilePlus" },
    { title: "My Claims", href: "/customer/claims", icon: "ClipboardList" },
    { title: "Profile", href: "/customer/profile", icon: "User" },
  ]

  const agentItems: NavItem[] = [
    { title: "Dashboard", href: "/agent/dashboard", icon: "Dashboard" },
    { title: "Customers", href: "/agent/customers", icon: "Users" },
    { title: "Policies", href: "/agent/policies", icon: "FileText" },
    { title: "Payments", href: "/agent/payments", icon: "CreditCard" },
    { title: "Claim Review", href: "/agent/claims/review", icon: "ClipboardCheck" },
    { title: "Claims", href: "/agent/claims", icon: "ClipboardList" },
    { title: "Issue Policy", href: "/agent/policies/issue", icon: "FilePlus" },
    { title: "Profile", href: "/agent/profile", icon: "User" },
  ]

  const adminItems: NavItem[] = [
    { title: "Dashboard", href: "/admin/dashboard", icon: "Dashboard" },
    { title: "Products", href: "/admin/products", icon: "Shield" },
    { title: "Plans", href: "/admin/plans", icon: "List" },
    { title: "Customers", href: "/admin/customers", icon: "Users" },
    { title: "Agents", href: "/admin/agents", icon: "UserRound" },
    { title: "Users", href: "/admin/users", icon: "UserCog" },
    { title: "All Policies", href: "/admin/policies", icon: "FileText" },
    { title: "Issue Policy", href: "/admin/policies/issue", icon: "FilePlus" },
    { title: "Payments", href: "/admin/payments", icon: "CreditCard" },
    { title: "Claims", href: "/admin/claims", icon: "ClipboardList" },
    { title: "Reports", href: "/admin/reports", icon: "BarChart3" },
    { title: "Integration DLQ", href: "/admin/integration/dlq", icon: "AlertTriangle" },
    { title: "Profile", href: "/admin/profile", icon: "User" },
  ]

  if (role === "ADMIN") return adminItems
  if (role === "AGENT") return agentItems
  return customerItems
}
