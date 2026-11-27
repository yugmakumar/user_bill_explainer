import { useContext, useEffect, useRef, useState } from 'react'
import { AttemptContext } from '../api/attempt.js'
import { confirmPayment, startPayment } from '../api/bills.js'

let checkoutScript

function loadCheckout() {
  if (window.Razorpay) return Promise.resolve(window.Razorpay)
  if (!checkoutScript) {
    checkoutScript = new Promise((resolve, reject) => {
      const script = document.createElement('script')
      script.src = 'https://checkout.razorpay.com/v1/checkout.js'
      script.onload = () => window.Razorpay ? resolve(window.Razorpay) : script.onerror()
      script.onerror = () => {
        checkoutScript = undefined
        script.remove()
        reject(new Error('Could not load Checkout. Try again.'))
      }
      document.head.append(script)
    })
  }
  return checkoutScript
}

export default function PayNow({ bill, refreshBill }) {
  const attemptId = useContext(AttemptContext)
  const active = useRef(null)
  const [confirmation, setConfirmation] = useState(null)
  const [busy, setBusy] = useState(false)
  const [paid, setPaid] = useState(false)
  const [message, setMessage] = useState('')
  const isPaid = paid || bill.paymentStatus === 'PAID'

  useEffect(() => () => active.current?.abort(), [])

  async function pay() {
    if (active.current) return
    const controller = new AbortController()
    active.current = controller
    setBusy(true)
    setMessage('')
    try {
      let status
      let result = confirmation
      if (!result) {
        const order = await startPayment(bill.billId, attemptId, controller.signal)
        status = order.status
        if (status === 'pending' && order.orderId) {
          const Checkout = await loadCheckout()
          controller.signal.throwIfAborted()
          result = await new Promise(resolve => {
            const checkout = new Checkout({
              key: order.keyId, order_id: order.orderId, amount: order.amountInSubunits,
              currency: order.currency, description: bill.billId,
              handler: resolve, modal: { ondismiss: () => resolve(null) },
            })
            controller.signal.addEventListener('abort', () => checkout.close(), { once: true })
            checkout.open()
          })
          if (!result) return
          setConfirmation(result)
        }
      }
      if (result) status = (await confirmPayment(result, attemptId)).status
      if (status === 'succeeded') {
        setPaid(true)
        refreshBill()
      } else {
        setMessage(status === 'pending' ? 'Waiting for payment confirmation.' : 'Payment could not be completed.')
      }
    } catch (error) {
      if (!controller.signal.aborted) setMessage(error instanceof TypeError ? 'Connection failed. Try again.' : error.message)
    } finally {
      active.current = null
      setBusy(false)
    }
  }

  return <div>
    <button type="button" className="action" onClick={pay}
      disabled={busy || isPaid || bill.billStatus !== 'ISSUED' || bill.totalAmount <= 0}>
      {isPaid ? 'Paid' : busy ? 'Please wait…' : confirmation ? 'Check payment status' : 'Pay Now'}
    </button>
    {message && <small role="status">{message}</small>}
  </div>
}
