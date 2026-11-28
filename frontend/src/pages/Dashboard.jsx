import { createContext, useContext, useEffect, useState } from 'react'
import { billPath, logout, generateBill, fetchIssuedBill, fetchBillHistory, useActiveUsers, useUserPlans, useBill, useCurrentUser, useBillHistory, useLatestBill, useDashboard, usePlan } from '../api/bills.js'

import PayNow from '../components/PayNow.jsx'
import { AttemptContext, newAttemptId } from '../api/attempt.js'

const SelectedPlanContext = createContext(null)

const monthLabel = (month, includeYear = true, style = 'long') => new Intl.DateTimeFormat('en-US', {
  month: style, year: includeYear ? 'numeric' : undefined, timeZone: 'UTC',
}).format(new Date(month + '-01T00:00:00Z'))

const billDate = new Intl.DateTimeFormat('en-IN', {
  day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC',
})

function cycleRange({ cycleStart, cycleEnd }) {
  if (!cycleStart || !cycleEnd) return 'Dates unavailable'
  return `${billDate.format(new Date(cycleStart))} – ${billDate.format(new Date(cycleEnd))}`
}

function issueDates(bill) {
  const issued = bill.issuedAt && new Date(bill.issuedAt)
  const due = issued && new Date(issued)
  if (due) due.setUTCDate(due.getUTCDate() + 15)

  return { issued, due }
}

function BillDates({ bill }) {
  const { issued, due } = issueDates(bill)
  return <dl className="bill-dates">
    {issued && <>
      <div><dt>Issue date</dt><dd>{billDate.format(issued)}</dd></div>
      <div><dt>Due date</dt><dd>{billDate.format(due)}</dd></div>
    </>}
    <div className="cycle"><dt>Billing cycle</dt><dd>{cycleRange(bill)}</dd></div>
  </dl>
}

const charges = [
  ['planFee', 'Plan fee'],
  ['extraDataCharge', 'Extra data', 'extraData', 'GB'],
  ['extraCallCharge', 'Extra calls', 'extraCalls', 'min'],
  ['roamingCharge', 'Roaming', 'roaming', 'day'],
]

function currencyFormatter(currency) {
  return new Intl.NumberFormat('en-IN', {
    style: 'currency', currency, minimumFractionDigits: 0, maximumFractionDigits: 2,
  }).format
}

function DashboardOverview() {
  const [attempt, setAttempt] = useState(0)
  const [today, setToday] = useState(() => new Date())
  useEffect(() => {
    const midnight = new Date(today.getFullYear(), today.getMonth(), today.getDate() + 1)
    const timer = setTimeout(() => setToday(new Date()), midnight.getTime() - Date.now())
    return () => clearTimeout(timer)
  }, [today])
  const dashboard = useDashboard(attempt)
  if (!dashboard.data) return <section className="card" role="status">
    {dashboard.status === 'loading' ? 'Loading plans…' : <>Plan details could not be loaded.
      <button onClick={() => setAttempt(value => value + 1)}>Retry</button></>}
  </section>

  const { plans, permissions } = dashboard.data
  return <>
    {permissions.includes('BILL_GRANT') && <div className="toolbar">
      <a className="generate-link" href="#generate">Generate bill</a>
    </div>}
    {plans.length ? <h2 className="service-heading">Your Services</h2> : <p className="card">No active plans.</p>}
    {plans.map(({ plan, latestBill }) => <PlanCard key={plan.planId} data={plan} latestBill={latestBill} today={today} />)}
  </>
}

function PlanBillMessage({ bill, today }) {
  const amount = currencyFormatter(bill.currency)(bill.totalAmount)
  let payment = ''
  if (bill.paymentStatus === 'PAID') {
    payment = 'Payment received.'
  } else if (bill.dueDate) {
    const calendarDay = Date.UTC(today.getFullYear(), today.getMonth(), today.getDate())
    const days = (Date.parse(bill.dueDate) - calendarDay) / 86400000
    const duration = `${Math.abs(days)} ${Math.abs(days) === 1 ? 'day' : 'days'}`
    if (days > 0) payment = `Payment due in ${duration}.`
    else if (days === 0) payment = 'Payment due today.'
    else payment = `Payment overdue by ${duration}.`
  }
  return <p className="plan-bill-message"><strong>{amount} bill generated. {payment}</strong></p>
}

const serviceIconPaths = {
  postpaid: 'M5 20v-3M9.5 20v-6.5M14 20v-10M18.5 20V4',
  prepaid: 'M6 2.5h7.5L18 7v14.5H6zM8.5 14.75h7M12 11v7.5M9.7 11h4.6a1.2 1.2 0 0 1 1.2 1.2v5.1a1.2 1.2 0 0 1-1.2 1.2H9.7a1.2 1.2 0 0 1-1.2-1.2v-5.1A1.2 1.2 0 0 1 9.7 11z',
  wifi: 'M2.8 9.2a13.5 13.5 0 0 1 18.4 0M5.9 12.6a9 9 0 0 1 12.2 0M9 16a4.5 4.5 0 0 1 6 0M12 19.4h.01',
}

// A small icon tile for the service type; nothing for an unknown service.
// Case, hyphens and spaces are ignored, so "Wi-Fi" and "wifi" match.
function ServiceIcon({ service }) {
  const path = serviceIconPaths[service?.toLowerCase().replace(/[^a-z]/g, '')]
  if (!path) return null
  return <span className="service-icon" aria-hidden="true">
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor"
      strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round">
      <path d={path} />
    </svg>
  </span>
}

function PlanCard({ data, latestBill, today }) {
  const [, setSelectedPlan] = useContext(SelectedPlanContext)
  const money = currencyFormatter(data.currency)
  const allowances = [
    data.includedDataGb > 0 && `${data.includedDataGb} GB data`,
    data.includedCallMinutes > 0 && `${data.includedCallMinutes} mins calls`,
  ].filter(Boolean)
  return <section className="card overview-card">
    <h2 className="service-title"><ServiceIcon service={data.service} />{data.service ?? 'Plan'}</h2>
    <p className="headline">{money(data.monthlyPlanFee)} <small>/ month + GST</small></p>
    {allowances.length > 0 && <p className="plan-summary">{allowances.join(' · ')}</p>}
    {latestBill && <PlanBillMessage bill={latestBill} today={today} />}
    <div className="bill-actions plan-actions">
      <a className="action" href={billPath('#plan', data.planId)} onClick={() => setSelectedPlan(data)}>View Plan</a>
      <a className="action primary" href={billPath('#bill', data.planId)} onClick={() => setSelectedPlan(data)}>View Bill</a>
    </div>
  </section>
}

const planIcon = {
  data: <><path d="M5 12a10 10 0 0 1 14 0M8 15a6 6 0 0 1 8 0" /><circle cx="12" cy="18" r="1" /></>,
  calls: <path d="M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a1 1 0 0 1-1 1A16 16 0 0 1 4 5a1 1 0 0 1 1-1" />,
  extra: <><circle cx="12" cy="12" r="8" /><path d="M12 8v8M8 12h8" /></>,
  roaming: <><circle cx="12" cy="12" r="8" /><path d="M4 12h16M12 4a12 12 0 0 1 0 16M12 4a12 12 0 0 0 0 16" /></>,
}

function PlanFeature({ icon, children }) {
  return <li>
    <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor"
      strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{planIcon[icon]}</svg>
    <span>{children}</span>
  </li>
}

function PlanDetails({ planId }) {
  const [selectedPlan] = useContext(SelectedPlanContext)
  if (!planId) return <p role="alert">No plan selected.</p>
  if (selectedPlan?.planId === planId) return <PlanFeatures data={selectedPlan} />
  return <LoadPlanDetails planId={planId} />
}

function LoadPlanDetails({ planId }) {
  const [attempt, setAttempt] = useState(0)
  const plan = usePlan(planId, attempt)
  if (plan.status === 'loading') return <p role="status">Loading plan…</p>
  if (plan.status !== 'ready') return <section className="card" role="status">
    Plan details could not be loaded.<button onClick={() => setAttempt(value => value + 1)}>Retry</button>
  </section>

  return <PlanFeatures data={plan.data} />
}

function PlanFeatures({ data }) {
  const money = currencyFormatter(data.currency)
  const features = [
    ['data', data.includedDataGb, <><strong>{data.includedDataGb} GB</strong> data</>],
    ['calls', data.includedCallMinutes, <><strong>{data.includedCallMinutes} minutes</strong> of calls</>],
    ['extra', data.extraDataRatePerGb, <><strong>{money(data.extraDataRatePerGb)}/GB</strong> after data limit</>],
    ['extra', data.extraCallRatePerMinute, <><strong>{money(data.extraCallRatePerMinute)}/minute</strong> after call limit</>],
    ['roaming', data.roamingRatePerDay, <><strong>{money(data.roamingRatePerDay)}/day</strong> roaming</>],
  ].filter(([, value]) => Number(value) > 0)
  return <section className="card plan-details">
    {data.service && <h2 className="service-title"><ServiceIcon service={data.service} />{data.service}</h2>}
    <p className="plan-price">{money(data.monthlyPlanFee)}<span>/month</span></p>
    <p className="plan-tax">+ GST</p>
    {features.length > 0 && <>
      <h3>Plan details</h3>
      <ul className="plan-features">
        {features.map(([icon, , text], index) => <PlanFeature key={index} icon={icon}>{text}</PlanFeature>)}
      </ul>
    </>}
  </section>
}

function GetPdf({ bill: currentBill, historyEntry, planId }) {
  const attemptId = useContext(AttemptContext)
  const [status, setStatus] = useState('ready')

  async function download() {
    setStatus('loading')
    try {
      const bill = historyEntry ? await fetchIssuedBill(historyEntry, attemptId, planId) : currentBill
      const { createBillPdf } = await import('../billPdf.js')
      const { issued, due } = issueDates(bill)
      const bytes = await createBillPdf(bill, {
        cycle: cycleRange(bill), issued: billDate.format(issued), due: billDate.format(due), charges,
      })
      const url = URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }))
      const link = document.createElement('a')
      link.href = url
      link.download = `${bill.billId}.pdf`
      document.body.append(link)
      link.click()
      link.remove()
      setTimeout(() => URL.revokeObjectURL(url), 60_000)
      setStatus('ready')
    } catch {
      setStatus('error')
    }
  }

  return <>
    <button type="button" className={historyEntry ? 'pdf-icon' : 'action primary'}
      onClick={download} disabled={status === 'loading'}
      aria-label={historyEntry ? `Download PDF for ${historyEntry.billId}` : undefined}>
      {historyEntry ? <svg width="21" height="22.5" viewBox="0 0 28 30" aria-hidden="true">
        <path d="M5 2h11l7 7v18H5z M16 2v8h7" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" />
        <text x="14" y="21" textAnchor="middle" fontSize="8" fontWeight="bold" fill="currentColor">PDF</text>
      </svg> : 'Get PDF'}
    </button>
    {status === 'error' && <small role="alert">Download failed. Tap again to retry.</small>}
  </>
}


function amountPayable(bill) {
  return bill.paymentStatus === 'PAID' ? 0 : bill.totalAmount
}

// The bill has no service name: use the plan picked on the overview, or load the plan.
function useBillService(planId) {
  const [selectedPlan] = useContext(SelectedPlanContext)
  const known = selectedPlan?.planId === planId ? selectedPlan.service : null
  const plan = usePlan(known ? null : planId, 0)
  return known ?? plan.data?.service
}

// The bill explanation written by the AI model, under a label so customers know where it came from.
function BillExplanation({ text }) {
  return <div className="bill-explanation">
    <p className="ai-label">
      {/* A large four-point sparkle with a small one, the usual sign for AI-written content. */}
      <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
        <path d="M10 3l1.9 5.1L17 10l-5.1 1.9L10 17l-1.9-5.1L3 10l5.1-1.9z" />
        <path d="M18 14l.9 2.1 2.1.9-2.1.9-.9 2.1-.9-2.1-2.1-.9 2.1-.9z" />
      </svg>
      AI summary
    </p>
    <p>{text}</p>
  </div>
}

function BillCard({ bill, refreshBill }) {
  const service = useBillService(bill.planId)
  return <section className="card overview-card">
    <div className="summary-heading">
      <h2 className="service-title"><ServiceIcon service={service} />
        {bill.billStatus === 'ESTIMATE' ? 'Estimated charges' : 'Amount payable'}</h2>
      <span className="status" data-status={bill.paymentStatus}>{(bill.paymentStatus ?? 'Estimate').toLowerCase()}</span>
    </div>
    <p className="headline">{currencyFormatter(bill.currency)(amountPayable(bill))}</p>
    {bill.explanation && <BillExplanation text={bill.explanation} />}
    <BillDates bill={bill} />
    <div className="bill-actions">
      <PayNow key={bill.billId} bill={bill} refreshBill={refreshBill} />
      {bill.billStatus === 'ISSUED' && <GetPdf bill={bill} />}
    </div>
  </section>
}

const historyStep = 4
const trendMonths = 6

const trendFilterLabels = { extraDataCharge: 'Data', extraCallCharge: 'Calls', roamingCharge: 'Roaming' }

function BillTrend({ bills }) {
  const [activeMonth, setActiveMonth] = useState(null)
  const [included, setIncluded] = useState({ extraDataCharge: true, extraCallCharge: true, roamingCharge: true })
  const visibleCharges = charges.filter(([key]) => key === 'planFee' || included[key])
  const allCharges = visibleCharges.length === charges.length
  const currentBill = bills[0]
  const latest = new Date(currentBill.billingMonth + '-01T00:00:00Z')
  const months = Array.from({ length: trendMonths }, (_, index) => {
    const date = new Date(latest)
    date.setUTCMonth(date.getUTCMonth() - (trendMonths - 1) + index)
    const month = date.toISOString().slice(0, 7)
    const bill = bills.find(entry => entry.billingMonth === month)
    // With every charge shown, the bar is the full bill including taxes. A filtered view sums
    // only the selected charges, before tax.
    let amount = null
    if (bill && allCharges) {
      amount = bill.totalAmount
    } else if (bill?.breakdown) {
      amount = visibleCharges.reduce((sum, [key]) => sum + bill.breakdown[key], 0)
    }
    return { month, date, bill, amount }
  })
  const planFee = currentBill.breakdown.planFee
  const max = Math.max(1, planFee, ...months.map(({ bill }) => bill?.totalAmount ?? 0))

  return <section className="card">
    <h2>Bill trend</h2>
    <p className="plan-line-label">Current plan fee · {currencyFormatter(currentBill.currency)(planFee)}</p>
    <div className="trend-chart">
      <ol className="bill-trend" style={{ '--plan-ratio': planFee / max }}>
        {months.map(({ month, date, bill, amount }) => <li key={month}>
          {amount !== null ? <button type="button" className="trend-column"
            aria-label={`${monthLabel(month)}, total ${currencyFormatter(bill.currency)(amount)}. Show bill breakup`}
            aria-expanded={activeMonth === month}
            aria-describedby={activeMonth === month ? 'trend-breakup' : undefined}
            onMouseEnter={() => setActiveMonth(month)} onMouseLeave={() => setActiveMonth(null)}
            onFocus={() => setActiveMonth(month)} onBlur={() => setActiveMonth(null)}
            onClick={() => setActiveMonth(month)}
            onKeyDown={event => { if (event.key === 'Escape') setActiveMonth(null) }}>
            <strong>{currencyFormatter(bill.currency)(amount)}</strong>
            <span className="trend-bar" style={{ height: `${100 * amount / max}%` }} />
          </button> : <span className="trend-missing">{bill ? 'Unavailable' : 'No bill'}</span>}
          {bill && activeMonth === month && <div className="trend-breakup" id="trend-breakup" role="tooltip">
            <b>{monthLabel(month)}</b>
            {bill.breakdown ? <dl>{visibleCharges.map(([key, label]) => <div key={key}>
              <dt>{label}</dt><dd>{currencyFormatter(bill.currency)(bill.breakdown[key])}</dd>
            </div>)}
            {allCharges && bill.breakdown.totalTax != null && <div>
              <dt>Total taxes</dt><dd>{currencyFormatter(bill.currency)(bill.breakdown.totalTax)}</dd>
            </div>}</dl> : <p>Breakup unavailable.</p>}
          </div>}
          <time dateTime={month} aria-label={monthLabel(month)}>
            {date.toLocaleString('en-IN', { month: 'short', timeZone: 'UTC' })}
            <small>{date.getUTCFullYear()}</small>
          </time>
        </li>)}
      </ol>
    </div>
    <div className="trend-filters" role="group" aria-label="Charges included in bill trend">
      {Object.entries(trendFilterLabels).map(([key, label]) => <label key={key}>
        <input type="checkbox" checked={included[key]}
          onChange={() => setIncluded(previous => ({ ...previous, [key]: !previous[key] }))} />
        {label}
      </label>)}
    </div>
  </section>
}

function BillHistory({ firstPage, retry, planId }) {
  const attemptId = useContext(AttemptContext)
  const [visibleCount, setVisibleCount] = useState(historyStep)
  const [bills, setBills] = useState(firstPage.bills)
  const [nextBefore, setNextBefore] = useState(firstPage.nextBefore)
  const [before, setBefore] = useState(null)
  const [status, setStatus] = useState('ready')

  useEffect(() => {
    if (!before) return
    const controller = new AbortController()
    fetchBillHistory(before, controller.signal, attemptId, planId).then(page => {
      if (controller.signal.aborted) return
      setBills(previous => [...previous, ...page.bills])
      setNextBefore(page.nextBefore)
      setStatus('ready')
    }).catch(() => {
      if (!controller.signal.aborted) setStatus('error')
    })
    return () => controller.abort()
  }, [before, attemptId, planId])

  const visibleBills = bills.slice(0, visibleCount)

  function showMore() {
    const count = visibleBills.length + historyStep
    setVisibleCount(count)
    if (count > bills.length && nextBefore) {
      setStatus('loading')
      setBefore(nextBefore)
    }
  }

  return <>
    <section className="card">
      <h2>Bill history</h2>
      {bills.length > 0 && <table className="bill-history">
        <thead><tr><th scope="col">Billing month</th><th scope="col">Bill amount</th></tr></thead>
        <tbody>{visibleBills.map(bill => <tr key={bill.billId}>
          <td><a href={billPath(bill.billId === bills[0].billId ? '#bill' : `#bill/${bill.billingMonth}`, planId)}>
            {monthLabel(bill.billingMonth)}
          </a></td>
          <td>{currencyFormatter(bill.currency)(bill.totalAmount)} <GetPdf historyEntry={bill} planId={planId} /></td>
        </tr>)}</tbody>
      </table>}
      {status === 'loading' && <p role="status">Loading bill history…</p>}
      {status === 'error' && <p role="status">Could not load bill history.<button onClick={retry}>Retry</button></p>}
      {status === 'ready' && !bills.length && <p>No issued bills.</p>}
      <div className="history-actions">
        {status === 'ready' && (visibleBills.length < bills.length || nextBefore) &&
          <button onClick={showMore}>View more</button>}
        {visibleBills.length > historyStep &&
          <button disabled={status === 'loading'} onClick={() => setVisibleCount(Math.max(historyStep, visibleBills.length - historyStep))}>View less</button>}
      </div>
    </section>
    {bills.length > 0 && <BillTrend bills={bills} />}
  </>
}

function usageLabel(bill, detailKey, unit) {
  const quantity = bill.breakdown[detailKey]?.quantity
  if (quantity == null) return 'Unavailable'
  return `${quantity} ${unit === 'day' && quantity !== 1 ? 'days' : unit}`
}

function BillChanges({ bills, billId }) {
  const index = bills.findIndex(entry => entry.billId === billId)
  if (index < 0 || index + 1 >= bills.length) return null
  const bill = bills[index]
  const prior = bills[index + 1]
  const money = currencyFormatter(bill.currency)
  const difference = bill.totalAmount - prior.totalAmount
  const priorLabel = monthLabel(prior.billingMonth, false, 'short')
  const changes = charges.map(([key, label, detailKey, unit]) => ({
    key, label, detailKey, unit, delta: bill.breakdown[key] - prior.breakdown[key],
  })).filter(change => change.delta !== 0 || change.key === 'roamingCharge')
    .sort((a, b) => Math.abs(b.delta) - Math.abs(a.delta))
  const usageLabels = { extraData: 'Data above plan', extraCalls: 'Calls above plan' }

  return <section className="card insights">
    <h2>Changes since {monthLabel(prior.billingMonth, false)}</h2>
    <p>{difference === 0 ? `Your bill stayed at ${money(bill.totalAmount)}.` :
      `Your bill went ${difference > 0 ? 'up' : 'down'} by ${money(Math.abs(difference))}, from ${money(prior.totalAmount)} to ${money(bill.totalAmount)}.`}</p>
    {changes.length > 0 && <div className="comparison-scroll">
      <table className="usage-comparison" aria-label="Usage and charge changes">
        <thead><tr>
          <th scope="col">Usage</th>
          <th scope="col">{monthLabel(prior.billingMonth, true, 'short')}</th>
          <th scope="col">{monthLabel(bill.billingMonth, true, 'short')}</th>
          <th scope="col">Change from {priorLabel}</th>
        </tr></thead>
        <tbody>{changes.map(({ key, label, detailKey, unit, delta }) => <tr key={key}>
          <th scope="row">{usageLabels[detailKey] ?? label}</th>
          <td>{detailKey ? usageLabel(prior, detailKey, unit) : money(prior.breakdown[key])}</td>
          <td>{detailKey ? usageLabel(bill, detailKey, unit) : money(bill.breakdown[key])}</td>
          <td>{delta === 0 ? 'No change' : `${delta > 0 ? '+' : '−'}${money(Math.abs(delta))}`}</td>
        </tr>)}</tbody>
      </table>
    </div>}
  </section>
}

function BillView({ bill, refreshBill }) {
  const money = currencyFormatter(bill.currency)

  return <>
    <BillCard bill={bill} refreshBill={refreshBill} />
    <section className="card">
      <h2>Bill breakup</h2>
      <dl>{charges.map(([key, label, detailKey, unit]) => {
        const usage = bill.breakdown[detailKey]
        return <div key={key}>
          <dt>{label}{usage && <small className="charge-rate">
            {usage.quantity} {unit === 'day' && usage.quantity !== 1 ? 'days' : unit} × {money(usage.unitRate)}/{unit}
          </small>}</dt>
          <dd>{money(bill.breakdown[key])}</dd>
        </div>
      })}
        {bill.breakdown.totalTax != null && <div><dt>Total taxes</dt><dd>{money(bill.breakdown.totalTax)}</dd></div>}
        <div><dt><strong>Total bill amount</strong></dt><dd>{money(bill.totalAmount)}</dd></div>
      </dl>
    </section>
  </>
}

function HistoricalBill({ month, retry, planId }) {
  const [revision, setRevision] = useState(0)
  const current = useBill(month, revision, planId)
  // History's before cursor is exclusive. Start at the next month to include the selected bill.
  const nextMonth = new Date(month + '-01T00:00:00Z')
  nextMonth.setUTCMonth(nextMonth.getUTCMonth() + 1)
  const history = useBillHistory(planId, 2, month === '9999-12' ? undefined : nextMonth.toISOString().slice(0, 7))
  if (!current.data) {
    return <section className="card" role="status">
      {current.status === 'loading' ? 'Loading your bill…' :
        current.status === 'pending' ? 'Bill pending generation.' :
        current.status === 'missing' ? 'No bill is available for this month.' : 'Your bill could not be loaded.'}
      {current.status !== 'loading' && <button onClick={retry}>Try again</button>}
    </section>
  }

  return <>
    <BillView bill={current.data} refreshBill={() => setRevision(value => value + 1)} />
    {current.data.billStatus === 'ISSUED' && history.data && <BillChanges bills={history.data.bills} billId={current.data.billId} />}
    {current.data.billStatus === 'ISSUED' && history.status === 'error' && <section className="card" role="status">
      The previous bill could not be loaded for comparison.<button onClick={retry}>Retry</button>
    </section>}
  </>
}

function GenerateBill({ retry }) {
  const attemptId = useContext(AttemptContext)
  const users = useActiveUsers()
  const [userId, setUserId] = useState('')
  const plans = useUserPlans(userId)
  const [planId, setPlanId] = useState('')
  const [month, setMonth] = useState(() => new Date().toISOString().slice(0, 7))
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')

  async function submit(event) {
    event.preventDefault()
    const recipient = users.data?.find(user => user.userId === userId)
    if (!recipient || !planId || !month || busy) return
    setBusy(true)
    setMessage('')
    try {
      const result = await generateBill(month, userId, planId, attemptId)
      setMessage(`Generated ${result.billId} (revision ${result.revision}) for ${recipient.name} (${userId}), ${planId}, for ${month}.`)
    } catch (error) {
      setMessage(error instanceof TypeError ? 'Connection lost. Check whether the bill was issued before trying again.' : error.message)
    } finally {
      setBusy(false)
    }
  }

  return <form className="card generate-form" onSubmit={submit}>
    <h2>Generate bill</h2>
    <label htmlFor="bill-user">User</label>
    <select id="bill-user" value={userId} disabled={busy || !users.data?.length} required
      onChange={event => { setUserId(event.target.value); setPlanId(''); setMessage('') }}>
      <option value="">Select a user</option>
      {users.data?.map(user => <option key={user.userId} value={user.userId}>{user.name} ({user.userId})</option>)}
    </select>
    {users.status === 'loading' && <p role="status">Loading active users…</p>}
    {users.status === 'ready' && !users.data.length && <p role="status">No active users available.</p>}
    {users.status !== 'ready' && users.status !== 'loading' && <p role="alert">
      Could not load active users. <button type="button" onClick={retry}>Retry</button>
    </p>}
    <label htmlFor="bill-plan">Plan</label>
    <select id="bill-plan" value={planId} required
      disabled={busy || !userId || plans.status !== 'ready' || !plans.data.length}
      onChange={event => { setPlanId(event.target.value); setMessage('') }}>
      <option value="">{userId ? 'Select a plan' : 'Select a user first'}</option>
      {userId && plans.data?.map(plan => <option key={plan.planId} value={plan.planId}>{plan.planId} ({plan.service})</option>)}
    </select>
    {userId && plans.status === 'loading' && <p role="status">Loading active plans…</p>}
    {userId && plans.status === 'ready' && !plans.data.length && <p role="status">This user has no active plans.</p>}
    {userId && (plans.status === 'error' || plans.status === 'missing') && <p role="alert">
      Could not load this user's plans. <button type="button" onClick={retry}>Retry</button>
    </p>}
    <label htmlFor="bill-month">Billing month</label>
    <input id="bill-month" type="month" value={month} disabled={busy} required
      onChange={event => { setMonth(event.target.value); setMessage('') }} />
    <button type="submit" className="action primary" disabled={busy || !month || !userId || !planId}>
      {busy ? 'Generating…' : 'Generate'}
    </button>
    {message && <p role="status">{message}</p>}
  </form>
}

function LatestBill({ retry, planId }) {
  const [revision, setRevision] = useState(0)
  const result = useLatestBill(revision, planId)
  const history = useBillHistory(planId, trendMonths)
  if (result.status === 'loading') return <p role="status">Loading your bill…</p>
  if (result.status === 'missing') return <p>{planId ? 'No bill has been issued for this plan yet.' : 'No bills available.'}</p>
  if (result.status !== 'ready') return <section className="card" role="status">
    Your bill could not be loaded.<button onClick={retry}>Retry</button>
  </section>
  return <>
    <BillView bill={result.data} refreshBill={() => setRevision(value => value + 1)} />
    {history.data ? <>
      <BillChanges bills={history.data.bills} billId={result.data.billId} />
      <BillHistory firstPage={history.data} retry={retry} planId={planId} />
    </> : history.status === 'loading' ? <p role="status">Loading bill history…</p> :
      <p role="status">Could not load bill history. <button onClick={retry}>Retry</button></p>}
  </>
}

function GenerationPage({ retry }) {
  const user = useCurrentUser()
  if (user.status === 'loading') return <p role="status">Checking access…</p>
  if (user.status !== 'ready') return <p role="alert">Could not check access. Reload to try again.</p>
  return user.data.permissions.includes('BILL_GRANT') ? <GenerateBill retry={retry} /> : <p role="alert">You don’t have permission to generate bills.</p>
}

export default function Dashboard() {
  const selectedPlanState = useState(null)
  const [hash, setHash] = useState(() => window.location.hash)
  const [route, query] = hash.split('?')
  const planId = new URLSearchParams(query).get('planId')
  const selectedMonth = /^#bill\/(\d{4}-(?:0[1-9]|1[0-2]))$/.exec(route)?.[1]
  const generate = hash === '#generate'
  const planPage = route === '#plan'
  const detail = route === '#bill' || Boolean(selectedMonth) || generate || planPage
  useEffect(() => {
    function navigate() {
      setHash(window.location.hash)
      window.scrollTo(0, 0)
    }
    window.addEventListener('hashchange', navigate)
    return () => window.removeEventListener('hashchange', navigate)
  }, [])
  return <SelectedPlanContext.Provider value={selectedPlanState}>
    <BillVisit key={hash} planId={planId} detail={detail} selectedMonth={selectedMonth} generate={generate} planPage={planPage} />
  </SelectedPlanContext.Provider>
}

function BillVisit({ planId, detail, selectedMonth, generate, planPage }) {
  const [attemptId, setAttemptId] = useState(() => detail ? newAttemptId() : null)
  const [retryCount, setRetryCount] = useState(0)
  function retry() {
    if (detail) setAttemptId(newAttemptId())
    else setRetryCount(count => count + 1)
  }
  return <AttemptContext.Provider value={attemptId}>
    <BillPage key={attemptId ?? retryCount} planId={planId} detail={detail} selectedMonth={selectedMonth} generate={generate} planPage={planPage} retry={retry} />
  </AttemptContext.Provider>
}

function BillPage({ planId, detail, selectedMonth, generate, planPage, retry }) {
  const [logoutState, setLogoutState] = useState('idle')

  async function handleLogout() {
    setLogoutState('pending')
    try {
      await logout()
      window.location.replace('/login')
    } catch {
      setLogoutState('error')
    }
  }

  return <main>
    <header>
      <span className="signal" aria-hidden="true"><i/><i/><i/></span>Telecom billing
      <button type="button" className="logout-button" title="Log out" aria-label="Log out"
        disabled={logoutState === 'pending'} onClick={handleLogout}>
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor"
          strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M10 4H5v16h5M9 12h12m-5-5 5 5-5 5" />
        </svg>
      </button>
    </header>
    {logoutState === 'error' && <p role="alert">Could not log out. Please try again.</p>}
    {detail && <div className="toolbar">
      <a className="back-link" href={selectedMonth ? billPath('#bill', planId) : '#overview'}>
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor"
          strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="m15 5-7 7 7 7" />
        </svg>
        {selectedMonth ? 'Latest bill' : 'Your services'}
      </a>
    </div>}
    {!detail ? <DashboardOverview /> : generate ? <GenerationPage retry={retry} />
      : planPage ? <PlanDetails planId={planId} /> : selectedMonth
      ? <HistoricalBill planId={planId} month={selectedMonth} retry={retry} />
      : <LatestBill planId={planId} retry={retry} />}
  </main>
}
