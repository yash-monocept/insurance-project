"use client"

import React from "react"
import { useAuth } from "@/context/AuthContext"
import { useToast } from "@/components/ui/use-toast"
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Button } from "@/components/ui/button"
import { useForm } from "react-hook-form"
import { z } from "zod"
import { zodResolver } from "@hookform/resolvers/zod"
import { Link, useNavigate } from "react-router-dom"
import type { RegisterRequest } from "@/services/api"

const schema = z.object({
  fullName: z.string().min(2, "Full name is required"),
  email: z.string().email("Invalid email"),
  // Must match RegisterRequest validation on the backend.
  password: z.string().min(8, "Password must be at least 8 characters"),
  mobileNumber: z.string().regex(/^[0-9+\- ]{7,20}$/, "Enter a valid mobile number"),
})

export default function Register() {
  const { register } = useAuth()
  const { toast } = useToast()
  const navigate = useNavigate()

  const form = useForm<{ fullName: string; email: string; password: string; mobileNumber: string }>({
    resolver: zodResolver(schema),
    defaultValues: { fullName: "", email: "", password: "", mobileNumber: "" },
  })

  const onSubmit = async (data: z.infer<typeof schema>) => {
    try {
      await register(data as RegisterRequest)
      // Nothing is created yet: the account only exists once the OTP is verified.
      toast({ title: "Verify your details", description: "We sent a 6-digit code to your email and phone." })
      navigate("/register/verify")
    } catch (err: any) {
      toast({
        variant: "destructive",
        title: "Registration failed",
        description: err.response?.data?.message || "Something went wrong",
      })
    }
  }

  return (
    <Card className="w-full max-w-md mx-auto mt-10 shadow-xl">
      <CardHeader className="text-center">
        <CardTitle className="text-2xl">Create account</CardTitle>
        <CardDescription>Join as a customer. It only takes a minute.</CardDescription>
      </CardHeader>
      <CardContent>
        <form onSubmit={form.handleSubmit(onSubmit)} className="space-y-4">
          <div className="space-y-2">
            <Label htmlFor="fullName">Full Name</Label>
            <Input id="fullName" placeholder="John Doe" {...form.register("fullName")} />
            {form.formState.errors.fullName && (
              <p className="text-sm text-destructive">{form.formState.errors.fullName.message}</p>
            )}
          </div>
          <div className="space-y-2">
            <Label htmlFor="email">Email</Label>
            <Input id="email" type="email" placeholder="you@example.com" {...form.register("email")} />
            {form.formState.errors.email && (
              <p className="text-sm text-destructive">{form.formState.errors.email.message}</p>
            )}
          </div>
          <div className="space-y-2">
            <Label htmlFor="mobileNumber">Mobile Number</Label>
            <Input id="mobileNumber" placeholder="+1-555-0000" {...form.register("mobileNumber")} />
            {form.formState.errors.mobileNumber && (
              <p className="text-sm text-destructive">{form.formState.errors.mobileNumber.message}</p>
            )}
          </div>
          <div className="space-y-2">
            <Label htmlFor="password">Password</Label>
            <Input id="password" type="password" {...form.register("password")} />
            {form.formState.errors.password && (
              <p className="text-sm text-destructive">{form.formState.errors.password.message}</p>
            )}
          </div>
          <div className="bg-blue-50 dark:bg-blue-950/40 rounded-lg p-3">
            <p className="text-sm text-blue-900 dark:text-blue-200">
              We'll send a one-time code to your email and phone. Your account is created once you verify it.
            </p>
          </div>
          <Button type="submit" className="w-full" disabled={form.formState.isSubmitting}>
            {form.formState.isSubmitting ? "Sending code..." : "Continue"}
          </Button>
        </form>
      </CardContent>
      <CardFooter className="flex flex-col gap-3">
        <p className="text-center text-sm text-gray-600 dark:text-gray-300">
          Already have an account?{" "}
          <Link to="/login" className="text-primary font-medium hover:underline">
            Sign in
          </Link>
        </p>
      </CardFooter>
    </Card>
  )
}
