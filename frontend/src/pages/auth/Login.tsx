"use client"

import React, { useState } from "react"
import { useAuth } from "@/context/AuthContext"
import { useToast } from "@/components/ui/use-toast"
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Button } from "@/components/ui/button"
import { OtpCodeForm } from "@/components/OtpCodeForm"
import { useForm } from "react-hook-form"
import { z } from "zod"
import { zodResolver } from "@hookform/resolvers/zod"
import { Link, useNavigate } from "react-router-dom"
import { dashboardForRole } from "@/lib/roles"

const identifierSchema = z
  .string()
  .trim()
  .min(3, "Enter your email or mobile number")
  .refine(
    (value) => z.string().email().safeParse(value).success || /^[0-9+\- ]{7,20}$/.test(value),
    "Enter a valid email or mobile number",
  )

const schema = z.object({
  identifier: identifierSchema,
  password: z.string().min(1, "Password is required"),
})

type SignInValues = z.infer<typeof schema>

/** An unverified account must pass this step before it receives a session. */
interface PendingVerification {
  identifier: string
  password: string
}

export default function Login() {
  const { login, verifyAccount, sendAccountOtp } = useAuth()
  const { toast } = useToast()
  const navigate = useNavigate()
  const [verification, setVerification] = useState<PendingVerification | null>(null)

  const form = useForm<SignInValues>({
    resolver: zodResolver(schema),
    defaultValues: { identifier: "", password: "" },
  })

  const onSubmit = async (data: SignInValues) => {
    try {
      const session = await login(data.identifier, data.password)
      toast({ title: "Logged in", description: "Welcome back!" })
      navigate(dashboardForRole(session.role), { replace: true })
    } catch (err: any) {
      if (err.response?.status === 403 && err.response?.data?.errorType === "ACCOUNT_NOT_VERIFIED") {
        // Correct password, but both contacts must be verified before sign-in.
        setVerification({ identifier: data.identifier, password: data.password })
        toast({
          title: "Verify your account",
          description:
            err.response?.data?.message ||
            "We sent a 6-digit code to your email and mobile number.",
        })
        return
      }
      toast({
        variant: "destructive",
        title: "Login failed",
        description: err.response?.data?.message || "Invalid credentials",
      })
    }
  }

  const handleVerify = async (code: string) => {
    if (!verification) return
    const session = await verifyAccount(verification.identifier, verification.password, code)
    toast({ title: "Account verified", description: "Your email and phone are verified. Welcome!" })
    navigate(dashboardForRole(session.role), { replace: true })
  }

  const handleResend = async () => {
    if (!verification) return
    await sendAccountOtp(verification.identifier, verification.password)
    toast({ title: "Code resent", description: "Check your email and phone for the new code." })
  }

  if (verification) {
    const isEmail = verification.identifier.includes("@")
    return (
      <Card className="w-full max-w-md mx-auto mt-10 shadow-xl">
        <CardHeader className="text-center">
          <CardTitle className="text-2xl">Verify your account</CardTitle>
          <CardDescription>
            Enter the 6-digit code we sent to your email and mobile number. You can use the app once
            both contacts are verified.
          </CardDescription>
        </CardHeader>
        <CardContent>
          <OtpCodeForm
            email={isEmail ? verification.identifier : undefined}
            mobileNumber={isEmail ? undefined : verification.identifier}
            submitLabel="Verify & sign in"
            onVerify={handleVerify}
            onResend={handleResend}
          />
        </CardContent>
        <CardFooter className="justify-center">
          <button
            type="button"
            onClick={() => setVerification(null)}
            className="text-sm text-gray-600 dark:text-gray-300 hover:underline"
          >
            Use a different account
          </button>
        </CardFooter>
      </Card>
    )
  }

  return (
    <Card className="w-full max-w-md mx-auto mt-10 shadow-xl">
      <CardHeader className="text-center">
        <CardTitle className="text-2xl">Welcome back</CardTitle>
        <CardDescription>Sign in with your email or mobile number</CardDescription>
      </CardHeader>
      <CardContent>
        <form onSubmit={form.handleSubmit(onSubmit)} className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor="identifier">Email or mobile number</Label>
            <Input
              id="identifier"
              type="text"
              autoComplete="username"
              placeholder="you@example.com or 9876543210"
              {...form.register("identifier")}
              aria-invalid={!!form.formState.errors.identifier}
            />
            {form.formState.errors.identifier && (
              <p className="text-sm text-destructive">{form.formState.errors.identifier.message}</p>
            )}
          </div>
          <div className="space-y-2">
            <Label htmlFor="password">Password</Label>
            <Input
              id="password"
              type="password"
              autoComplete="current-password"
              {...form.register("password")}
              aria-invalid={!!form.formState.errors.password}
            />
            {form.formState.errors.password && (
              <p className="text-sm text-destructive">{form.formState.errors.password.message}</p>
            )}
          </div>
          <Button type="submit" className="w-full" disabled={form.formState.isSubmitting}>
            {form.formState.isSubmitting ? "Signing in..." : "Sign in"}
          </Button>
        </form>
      </CardContent>
      <CardFooter className="flex flex-col gap-3">
        <p className="text-center text-sm text-gray-600 dark:text-gray-300">
          Don't have an account?{" "}
          <Link to="/register" className="text-primary font-medium hover:underline">
            Create an account
          </Link>
        </p>
      </CardFooter>
    </Card>
  )
}
