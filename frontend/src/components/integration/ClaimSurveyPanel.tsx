"use client"

import React, { useState } from "react"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { useToast } from "@/components/ui/use-toast"
import { useAuth } from "@/context/AuthContext"
import { submitClaimSurvey } from "@/services/api"
import { useIntegrationStatus } from "@/hooks/useIntegrationStatus"
import {
  buildClaimSurveyEnvelope,
  extractApiErrorMessage,
  isFailureIntegrationStatus,
  isTerminalIntegrationStatus,
} from "@/lib/integration"
import { IntegrationStatusBadge } from "@/components/integration/IntegrationStatusBadge"
import { IntegrationTimeline } from "@/components/integration/IntegrationTimeline"
import type { ClaimSurveyPayload, IntegrationStatus } from "@/types"
import { Loader2, RefreshCw, Send } from "lucide-react"

export interface SurveyClaim {
  claimNumber: string
  policyNumber: string
  incidentDate: string
  claimAmount: number
  customerName: string
}

interface SurveyFormState {
  surveyType: ClaimSurveyPayload["surveyType"]
  registrationNumber: string
  make: string
  model: string
  manufactureYear: string
  city: string
  state: string
  contactMobile: string
  contactEmail: string
}

const MOBILE_PATTERN = /^\+?[0-9]{7,15}$/
const REGISTRATION_PATTERN = /^[A-Z0-9-]{4,20}$/

function validateForm(form: SurveyFormState): string | null {
  if (!form.registrationNumber.trim()) return "Vehicle registration number is required."
  if (!REGISTRATION_PATTERN.test(form.registrationNumber.trim().toUpperCase())) {
    return "Registration number must be 4-20 characters using letters, digits or hyphens."
  }
  if (!form.make.trim()) return "Vehicle make is required."
  if (!form.model.trim()) return "Vehicle model is required."
  if (!form.city.trim()) return "Incident city is required."
  if (form.contactMobile.trim() && !MOBILE_PATTERN.test(form.contactMobile.trim())) {
    return "Contact mobile must be 7-15 digits, optionally prefixed with +."
  }
  return null
}

/**
 * M10 submit + async status UI. Submits a `CLAIM.SURVEY.REQUEST` envelope for
 * the claim, shows the pending state returned by `202 Accepted`, polls the
 * status endpoint with exponential backoff until a terminal status, renders
 * the status timeline, and gives the user explicit error/retry states.
 */
export default function ClaimSurveyPanel({ claim }: { claim: SurveyClaim }) {
  const { user } = useAuth()
  const { toast } = useToast()

  const [form, setForm] = useState<SurveyFormState>(() => ({
    surveyType: "MOTOR_DAMAGE_ASSESSMENT",
    registrationNumber: "",
    make: "",
    model: "",
    manufactureYear: "",
    city: "",
    state: "",
    contactMobile: "",
    contactEmail: user?.email ?? "",
  }))
  const [formError, setFormError] = useState<string | null>(null)
  const [submitError, setSubmitError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const [correlationId, setCorrelationId] = useState<string | null>(null)
  const [submittedStatus, setSubmittedStatus] = useState<IntegrationStatus | null>(null)
  const [submittedReference, setSubmittedReference] = useState<string | null>(null)

  const poll = useIntegrationStatus(correlationId, { enabled: Boolean(correlationId) })

  const updateField = (field: keyof SurveyFormState) => (
    event: React.ChangeEvent<HTMLInputElement | HTMLSelectElement>,
  ) => {
    setForm((previous) => ({ ...previous, [field]: event.target.value }))
  }

  const handleSubmit = async (event?: React.FormEvent) => {
    event?.preventDefault()
    setFormError(null)
    setSubmitError(null)
    const validationError = validateForm(form)
    if (validationError) {
      setFormError(validationError)
      return
    }
    let envelope
    try {
      envelope = buildClaimSurveyEnvelope({ user: user ?? {}, claim, form })
    } catch (error: any) {
      setFormError(error?.message || "Unable to build the survey request.")
      return
    }

    setSubmitting(true)
    try {
      const response = await submitClaimSurvey(envelope)
      const body = response.data
      if (!body || body.success === false || !body.data) {
        throw new Error(body?.message || "The survey request was not accepted.")
      }
      const result = body.data
      setCorrelationId(result.correlationId)
      setSubmittedStatus(result.status)
      setSubmittedReference(result.partnerReference ?? null)
      toast({
        title: "Survey requested",
        description: `Request ${result.correlationId} sent to the partner.`,
      })
    } catch (error: any) {
      setSubmitError(extractApiErrorMessage(error, "Unable to submit the survey request."))
      toast({
        variant: "destructive",
        title: "Survey request failed",
        description: extractApiErrorMessage(error, "Unable to submit the survey request."),
      })
    } finally {
      setSubmitting(false)
    }
  }

  const currentStatus = poll.status?.status ?? submittedStatus
  const partnerReference = poll.status?.partnerReference ?? submittedReference
  const failureStatus = isFailureIntegrationStatus(currentStatus)
  const completed = currentStatus === "COMPLETED"
  const terminal = isTerminalIntegrationStatus(currentStatus)

  return (
    <Card>
      <CardHeader>
        <CardTitle>Partner Survey Request</CardTitle>
        <p className="text-sm text-gray-500 dark:text-gray-400">
          Request a motor survey from X Bank. The partner answers asynchronously; this panel
          tracks the request until it completes.
        </p>
      </CardHeader>
      <CardContent className="space-y-5">
        <form onSubmit={handleSubmit} className="space-y-4" noValidate>
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div className="space-y-2">
              <Label htmlFor="survey-type">Survey type</Label>
              <select
                id="survey-type"
                value={form.surveyType}
                onChange={updateField("surveyType")}
                className="flex h-10 w-full rounded-md border border-input bg-background px-3 py-2 text-sm ring-offset-background focus:outline-none focus:ring-2 focus:ring-ring focus:ring-offset-2"
              >
                <option value="MOTOR_DAMAGE_ASSESSMENT">Motor damage assessment</option>
                <option value="MOTOR_THEFT_INVESTIGATION">Motor theft investigation</option>
              </select>
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-registration">Registration number</Label>
              <Input
                id="survey-registration"
                value={form.registrationNumber}
                onChange={updateField("registrationNumber")}
                placeholder="KA01AB1234"
                maxLength={20}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-make">Vehicle make</Label>
              <Input
                id="survey-make"
                value={form.make}
                onChange={updateField("make")}
                placeholder="Maruti"
                maxLength={60}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-model">Vehicle model</Label>
              <Input
                id="survey-model"
                value={form.model}
                onChange={updateField("model")}
                placeholder="Swift"
                maxLength={60}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-year">Manufacture year (optional)</Label>
              <Input
                id="survey-year"
                type="number"
                min={1900}
                max={2100}
                value={form.manufactureYear}
                onChange={updateField("manufactureYear")}
                placeholder="2022"
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-city">Incident city</Label>
              <Input
                id="survey-city"
                value={form.city}
                onChange={updateField("city")}
                placeholder="Bengaluru"
                maxLength={80}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-state">Incident state (optional)</Label>
              <Input
                id="survey-state"
                value={form.state}
                onChange={updateField("state")}
                placeholder="KA"
                maxLength={80}
              />
            </div>
            <div className="space-y-2">
              <Label htmlFor="survey-mobile">Contact mobile (optional)</Label>
              <Input
                id="survey-mobile"
                value={form.contactMobile}
                onChange={updateField("contactMobile")}
                placeholder="9876543210"
                maxLength={16}
              />
            </div>
          </div>

          {formError && (
            <div
              role="alert"
              data-testid="survey-form-error"
              className="rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
            >
              {formError}
            </div>
          )}

          <div className="flex flex-wrap items-center gap-2">
            <Button type="submit" disabled={submitting}>
              {submitting ? (
                <Loader2 size={16} className="animate-spin" />
              ) : (
                <Send size={16} />
              )}
              {submitting ? "Submitting…" : "Submit survey request"}
            </Button>
            {claim.claimAmount !== undefined && claim.claimAmount !== null && (
              <span className="text-xs text-gray-500 dark:text-gray-400">
                Claim amount: ₹{Number(claim.claimAmount).toLocaleString()}
              </span>
            )}
          </div>
        </form>

        {submitError && (
          <div
            role="alert"
            data-testid="survey-submit-error"
            className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
          >
            <span>{submitError}</span>
            <Button type="button" variant="outline" size="sm" onClick={() => handleSubmit()}>
              Try again
            </Button>
          </div>
        )}

        {correlationId && (
          <div
            data-testid="integration-status-section"
            className="space-y-4 rounded-md border border-gray-200 dark:border-gray-700 p-4"
          >
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <div className="text-xs uppercase tracking-wider text-gray-500 dark:text-gray-400">
                  Survey request
                </div>
                <div
                  className="font-mono text-xs text-gray-700 dark:text-gray-200 break-all"
                  data-testid="integration-correlation-id"
                >
                  {correlationId}
                </div>
              </div>
              <div className="flex items-center gap-2">
                {currentStatus && (
                  <IntegrationStatusBadge status={currentStatus} testId="integration-current-status" />
                )}
              </div>
            </div>

            {partnerReference && (
              <div className="text-sm text-gray-700 dark:text-gray-300">
                Partner reference: <span className="font-mono">{partnerReference}</span>
              </div>
            )}

            {poll.isPolling && !poll.error && (
              <div
                data-testid="integration-polling"
                className="flex items-center gap-2 text-sm text-gray-600 dark:text-gray-300"
              >
                <Loader2 size={16} className="animate-spin" />
                {terminal
                  ? "Refreshing status…"
                  : "Waiting for the partner's survey result…"}
              </div>
            )}

            {poll.error && (
              <div
                role="alert"
                data-testid="integration-status-error"
                className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
              >
                <span>{poll.error}</span>
                <Button type="button" variant="outline" size="sm" onClick={poll.retry}>
                  <RefreshCw size={14} /> Retry status check
                </Button>
              </div>
            )}

            {failureStatus && !poll.error && (
              <div
                role="alert"
                data-testid="integration-failure"
                className="rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
              >
                <div className="font-medium">The survey request did not complete.</div>
                {poll.status?.failureCode && (
                  <div className="font-mono text-xs">{poll.status.failureCode}</div>
                )}
                {poll.status?.failureMessage && <div>{poll.status.failureMessage}</div>}
                <div className="mt-1 text-xs">
                  Fix the cause and submit a new survey request above.
                </div>
              </div>
            )}

            {completed && !poll.error && (
              <div
                data-testid="integration-completed"
                className="rounded-md border border-emerald-300 bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:border-emerald-800 dark:bg-emerald-950/40 dark:text-emerald-200"
              >
                Survey completed. The partner result has been applied to this claim.
              </div>
            )}

            {poll.status?.timeline && poll.status.timeline.length > 0 && (
              <div className="space-y-2">
                <div className="text-xs uppercase tracking-wider text-gray-500 dark:text-gray-400">
                  Status timeline
                </div>
                <IntegrationTimeline timeline={poll.status.timeline} />
              </div>
            )}
          </div>
        )}
      </CardContent>
    </Card>
  )
}
