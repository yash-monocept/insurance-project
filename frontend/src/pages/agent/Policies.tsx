"use client"

import { useState } from "react"
import { useMutation, useQueryClient } from "@tanstack/react-query"
import { useToast } from "@/components/ui/use-toast"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table"
import { Badge } from "@/components/ui/badge"
import { cancelPolicy, getAllPolicies } from "@/services/api"
import { Search, RefreshCw } from "lucide-react"
import { Pagination } from "@/components/Pagination"
import { usePagedList } from "@/hooks/usePagedList"
import { useDebouncedValue } from "@/hooks/useDebouncedValue"

const STATUS_COLOR: Record<string, string> = {
  PENDING_PAYMENT: "bg-amber-100 dark:bg-amber-900 text-amber-800 dark:text-amber-300",
  ACTIVE: "bg-emerald-100 dark:bg-emerald-900 text-emerald-800 dark:text-emerald-300",
  EXPIRED: "bg-gray-100 dark:bg-gray-800 text-gray-800 dark:text-gray-100",
  CANCELLED: "bg-rose-100 dark:bg-rose-900 text-rose-800 dark:text-rose-300",
}

export default function AgentPolicies() {
  const { toast } = useToast()
  const queryClient = useQueryClient()
  const [search, setSearch] = useState("")
  const [statusFilter, setStatusFilter] = useState("")
  const keyword = useDebouncedValue(search)
  const { records: rows, pageInfo, setPage, isLoading, isFetching } = usePagedList({
    queryKey: ["agent-policies"],
    fetcher: getAllPolicies,
    filters: { status: statusFilter, keyword },
  })

  const cancelMut = useMutation({
    mutationFn: cancelPolicy,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ["agent-policies"] })
      toast({ title: "Policy cancelled", description: "The policy has been cancelled successfully." })
    },
    onError: (e: any) => toast({ variant: "destructive", title: "Cancel failed", description: e.response?.data?.message }),
  })

  if (isLoading) return <div className="flex h-[400px] items-center justify-center"><div className="h-8 w-32 animate-pulse rounded-full bg-gray-200 dark:bg-gray-700" /></div>

  return (
    <div className="space-y-6">
      <div className="flex flex-col sm:flex-row sm:items-center sm:justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 dark:text-gray-100">Policies</h1>
          <p className="text-gray-600 dark:text-gray-300">View all policies.</p>
        </div>
        <div className="flex items-center gap-2">
          <div className="relative w-64">
            <Search className="absolute left-3 top-2.5 h-4 w-4 text-gray-400 dark:text-gray-400" />
            <Input placeholder="Search policies..." value={search} onChange={(e) => setSearch(e.target.value)} className="pl-9" />
          </div>
          <select value={statusFilter} onChange={(e) => setStatusFilter(e.target.value)} className="border border-gray-300 dark:border-gray-600 rounded-md px-3 py-2 text-sm bg-white dark:bg-gray-800">
            <option value="">All Status</option>
            <option value="PENDING_PAYMENT">Pending Payment</option>
            <option value="ACTIVE">Active</option>
            <option value="EXPIRED">Expired</option>
            <option value="CANCELLED">Cancelled</option>
          </select>
        </div>
      </div>
      <Card>
        <CardHeader><CardTitle>Policies</CardTitle></CardHeader>
        <CardContent>
          <div className="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Policy #</TableHead>
                  <TableHead>Customer</TableHead>
                  <TableHead>Plan</TableHead>
                  <TableHead>Status</TableHead>
                  <TableHead className="text-right">Actions</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {(rows || []).map((p: any) => (
                  <TableRow key={p.id}>
                    <TableCell className="font-mono text-sm">{p.policyNumber}</TableCell>
                    <TableCell>{p.customerName}</TableCell>
                    <TableCell>{p.planName}</TableCell>
                    <TableCell><Badge className={STATUS_COLOR[p.policyStatus] || "bg-gray-100 dark:bg-gray-800"}>{p.policyStatus.replace(/_/g, " ")}</Badge></TableCell>
                    <TableCell className="text-right flex flex-col gap-1 sm:flex-row sm:flex-nowrap">
                      {p.policyStatus !== "CANCELLED" && p.policyStatus !== "EXPIRED" && (
                        <Button size="sm" variant="outline" onClick={() => cancelMut.mutate(p.id)}>
                          <RefreshCw size={16} /> Cancel
                        </Button>
                      )}
                    </TableCell>
                  </TableRow>
                ))}
                {(rows || []).length === 0 && (
                  <TableRow><TableCell colSpan={5} className="text-center py-8 text-gray-500 dark:text-gray-400">No policies found.</TableCell></TableRow>
                )}
              </TableBody>
            </Table>
          </div>
          <Pagination pageInfo={pageInfo} onPageChange={setPage} isFetching={isFetching} />
        </CardContent>
      </Card>
    </div>
  )
}
