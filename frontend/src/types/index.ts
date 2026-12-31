export interface User {
  id: number
  fullName: string
  email: string
  mobileNumber: string
  role: "ADMIN" | "AGENT" | "CUSTOMER"
  active: boolean
  createdDate: string
  updatedDate: string
}

export interface Customer {
  id: number
  fullName: string
  email: string
  mobileNumber: string
  dateOfBirth?: string
  address?: string
  city?: string
  state?: string
  pinCode?: string
  nomineeName?: string
  nomineeRelation?: string
  createdDate: string
  updatedDate: string
}

export interface InsuranceProduct {
  id: number
  productName: string
  productType: "HEALTH" | "MOTOR" | "LIFE" | "TRAVEL"
  description?: string
  active: boolean
  createdDate: string
  updatedDate: string
}

export interface PolicyPlan {
  id: number
  productId: number
  productName: string
  productType: string
  planName: string
  coverageAmount: number
  premiumAmount: number
  premiumType: "ONE_TIME" | "ANNUAL"
  durationYears: number
  termsAndConditions?: string
  active: boolean
  createdDate: string
  updatedDate: string
}

export interface Policy {
  id: number
  policyNumber: string
  customerName: string
  customerEmail: string
  planName: string
  productType: string
  coverageAmount: number
  premiumAmount: number
  premiumType: string
  startDate: string
  endDate: string
  policyStatus: "PENDING_PAYMENT" | "ACTIVE" | "EXPIRED" | "CANCELLED"
  totalPremiumPaid: number
  createdDate: string
  updatedDate: string
}

export interface PremiumPayment {
  id: number
  policyNumber: string
  amount: number
  paymentDate: string
  paymentMode: "UPI" | "CARD" | "NET_BANKING" | "CASH"
  transactionReference: string
  paymentStatus: "SUCCESS" | "FAILED" | "PENDING"
}

export interface Claim {
  id: number
  claimNumber: string
  policyNumber: string
  customerName: string
  claimAmount: number
  claimReason: string
  incidentDate: string
  claimStatus:
    | "SUBMITTED"
    | "UNDER_REVIEW"
    | "RECOMMENDED_FOR_APPROVAL"
    | "RECOMMENDED_FOR_REJECTION"
    | "APPROVED"
    | "REJECTED"
  agentRemarks?: string
  adminRemarks?: string
  createdDate: string
  updatedDate: string
}

export interface ClaimStatusHistory {
  id: number
  previousStatus?: string
  newStatus: string
  remarks?: string
  updatedBy: string
  updatedDate: string
}

export interface AuthResponse {
  /** Database id of the signed-in user; used as the envelope actor id. */
  id?: number
  token: string
  tokenType: string
  email: string
  role: string
  expiryTime: number
  fullName?: string
  active?: boolean
}

export interface ApiResponse<T = any> {
  success: boolean
  message: string
  data: T | null
  timestamp: string
}

export interface PageResponse<T = any> {
  records: T[]
  currentPage: number
  pageSize: number
  totalRecords: number
  totalPages: number
  lastPage: boolean
  sortField?: string
  sortDirection?: string
}

export interface ClaimDocumentResponse {
  id: number
  documentName: string
  documentType?: string
  documentReference?: string
  uploadedDate: string
}

export interface DashboardData {
  [key: string]: any
}

// ---------- Partner integration (M7/M9/M10) ----------

export type IntegrationStatus =
  | "RECEIVED"
  | "VALIDATED"
  | "SUBMITTED"
  | "AWAITING_CALLBACK"
  | "CALLBACK_RECEIVED"
  | "APPLIED"
  | "COMPLETED"
  | "FAILED"
  | "TIMED_OUT"
  | "DEAD_LETTERED"

export interface IntegrationTimelineEntry {
  changedAt: string
  previousStatus: IntegrationStatus | null
  newStatus: IntegrationStatus
  reason?: string | null
}

export interface IntegrationRequestStatus {
  correlationId: string
  partnerCode: string
  messageType: string
  status: IntegrationStatus
  partnerReference?: string | null
  failureCode?: string | null
  failureMessage?: string | null
  createdAt: string
  updatedAt: string
  completedAt?: string | null
  timeline: IntegrationTimelineEntry[]
}

export interface IntegrationSubmitResponse {
  correlationId: string
  status: IntegrationStatus
  partnerReference?: string | null
}

export interface IntegrationRecoveryResponse {
  newCorrelationId: string
  originalCorrelationId: string
  status: string
  partnerReference?: string | null
}

export interface IntegrationDlqEntry {
  correlationId: string
  partnerCode: string
  messageType: string
  status: IntegrationStatus
  failureCode?: string | null
  failureMessage?: string | null
  updatedAt: string
  completedAt?: string | null
}

export interface ClaimSurveyVehicle {
  registrationNumber: string
  make: string
  model: string
  manufactureYear?: number
}

export interface ClaimSurveyPayload {
  claimNumber: string
  policyNumber: string
  incidentDate: string
  surveyType: "MOTOR_DAMAGE_ASSESSMENT" | "MOTOR_THEFT_INVESTIGATION"
  vehicle: ClaimSurveyVehicle
  incidentLocation?: { city: string; state?: string }
  claimAmount: { amount: string; currency: string }
  contact?: { name?: string; mobile?: string; email?: string }
}

export interface ClaimSurveyEnvelope {
  header: {
    messageId: string
    correlationId: string
    causationId: null
    messageType: "CLAIM.SURVEY.REQUEST"
    schemaVersion: "1.0"
    timestamp: string
    source: "INSURANCE_MS"
    target: string
    idempotencyKey: string
  }
  request: {
    metadata: {
      source: "CUSTOMER_PORTAL" | "AGENT_PORTAL" | "ADMIN_PORTAL"
      company: string
      actor: { type: "USER"; id: string; role: string }
    }
    payload: ClaimSurveyPayload
  }
}
