import { useContext, useEffect, useState } from 'react'

import { AttemptContext } from './attempt.js'

// Wait this many milliseconds before each retry, doubling the delay each time.
const retryDelays = [500, 1000, 2000]
const retryStatuses = new Set([502, 503, 504])

function waitForRetry(delay, signal) {
  return new Promise((resolve, reject) => {
    signal?.throwIfAborted()
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort)
      resolve()
    }, delay)
    // Cancelling during the wait also cancels the next attempt.
    function onAbort() {
      clearTimeout(timer)
      reject(signal.reason)
    }
    signal?.addEventListener('abort', onAbort, { once: true })
  })
}

function csrfHeaders() {
  const token = document.cookie.split('; ').find(cookie => cookie.startsWith('XSRF-TOKEN='))
  return token ? { 'X-XSRF-TOKEN': decodeURIComponent(token.slice('XSRF-TOKEN='.length)) } : {}
}

export async function logout() {
  const response = await fetch('/logout', { method: 'POST', headers: csrfHeaders() })
  if (!response.ok) throw new Error('Logout failed')
}

async function fetchBilling(path, attemptId, signal, method = 'GET', { retry = true, ...extra } = {}) {
  const headers = { ...extra.headers }
  if (method === 'POST') Object.assign(headers, csrfHeaders())
  if (attemptId) headers['X-Client-Trace-ID'] = attemptId
  const options = { ...extra, method, signal, headers }
  async function request() {
    const response = await fetch(path, options)
    if (response.status === 401) window.location.replace('/login')
    return response
  }
  if (!retry) return request()
  for (const delay of retryDelays) {
    try {
      const response = await request()
      // Retry temporary server failures. Let callers handle other statuses, including 404 and 409.
      if (!retryStatuses.has(response.status)) return response
    } catch (error) {
      // Fetch reports network failures as TypeError. Propagate cancellations and other errors.
      if (signal?.aborted || !(error instanceof TypeError)) throw error
    }
    await waitForRetry(delay, signal)
  }
  // After the last delay, pass the fourth attempt's response or error back to the caller.
  return request()
}

const billsPath = '/api/v1/me/bills'

export function billPath(path, planId, before, count) {
  const query = new URLSearchParams()
  if (planId) query.set('planId', planId)
  if (before) query.set('before', before)
  if (count) query.set('count', count)
  return query.size ? `${path}?${query}` : path
}

export function useBill(month, attempt, planId) {
  return useBillingResource(month && billPath(`${billsPath}/${month}`, planId), attempt)
}

export async function startPayment(billId, attemptId, signal) {
  const response = await fetchBilling(`/api/v1/bills/${encodeURIComponent(billId)}/payments`,
    attemptId, signal, 'POST')
  if (!response.ok) throw new Error('Could not start payment. Try again.')
  return response.json()
}

export async function confirmPayment(result, attemptId) {
  const { razorpay_order_id, razorpay_payment_id, razorpay_signature } = result
  const response = await fetchBilling('/api/v1/payments/confirm', attemptId, undefined, 'POST', {
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ razorpay_order_id, razorpay_payment_id, razorpay_signature }),
  })
  if (!response.ok) throw new Error('Could not confirm payment. Check its status again.')
  return response.json()
}

export async function explainBill(month, attemptId) {
  const path = `${billsPath}/${encodeURIComponent(month)}/explanation`
  const response = await fetchBilling(path, attemptId, undefined, 'POST')
  if (!response.ok) throw new Error('Could not explain this bill')
}

export function useActiveUsers() {
  return useBillingResource('/api/v1/users/active')
}

export function useUserPlans(userId) {
  return useBillingResource(userId && `/api/v1/users/${encodeURIComponent(userId)}/plans`)
}

export async function generateBill(month, userId, planId, attemptId) {
  const response = await fetchBilling(`/api/v1/bills/${encodeURIComponent(month)}/generate`, attemptId, undefined, 'POST', {
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ userId, planId }),
    retry: false, // Each successful submission creates a bill revision.
  })
  const body = await response.json().catch(() => ({}))
  if (!response.ok) throw new Error(body.detail ?? 'Could not generate the bill')
  return body
}

export async function fetchIssuedBill(entry, attemptId, planId) {
  const response = await fetchBilling(billPath(`${billsPath}/${encodeURIComponent(entry.billingMonth)}`, planId), attemptId)
  if (!response.ok) throw new Error('Could not load issued bill')
  const bill = await response.json()
  if (bill.billStatus !== 'ISSUED' || bill.billId !== entry.billId) {
    throw new Error('Issued bill does not match history entry')
  }
  return bill
}

export async function fetchBillHistory(before, signal, attemptId, planId) {
  const response = await fetchBilling(billPath(`${billsPath}/history`, planId, before), attemptId, signal)
  if (!response.ok) throw new Error('Could not load bill history')
  return response.json()
}

export function usePlan(planId, attempt) {
  return useBillingResource(planId && `/api/v1/plans/${encodeURIComponent(planId)}`, attempt)
}

export function useDashboard(attempt) {
  return useBillingResource('/api/v1/me/dashboard', attempt)
}

export function useCurrentUser() {
  return useBillingResource('/api/me')
}

export function useLatestBill(attempt, planId) {
  return useBillingResource(billPath(`${billsPath}/latest`, planId), attempt)
}

export function useBillHistory(planId, count, before) {
  return useBillingResource(billPath(`${billsPath}/history`, planId, before, count))
}

function useBillingResource(path, attempt) {
  const attemptId = useContext(AttemptContext)
  const [result, setResult] = useState({ status: 'loading' })

  useEffect(() => {
    if (!path) return
    const controller = new AbortController()

    async function load() {
      try {
        const response = await fetchBilling(path, attemptId, controller.signal)
        if (response.status === 409) {
          const problem = await response.json()
          if (!controller.signal.aborted) {
            setResult({ status: problem.code === 'BILL_NOT_ISSUED' ? 'pending' : 'error' })
          }
          return
        }
        if (response.status === 404) {
          setResult({ status: 'missing' })
          return
        }
        if (!response.ok) throw new Error('Could not load bill')
        const data = await response.json()
        if (!controller.signal.aborted) setResult({ status: 'ready', data })
      } catch {
        if (!controller.signal.aborted) setResult({ status: 'error' })
      }
    }

    load()
    return () => controller.abort()
  }, [path, attempt, attemptId])

  return result
}
