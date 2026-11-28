import { PDFDocument, StandardFonts, rgb } from 'pdf-lib'

export async function createBillPdf(bill, { cycle, issued, due, charges }) {
  const pdf = await PDFDocument.create()
  pdf.setTitle(`Telecom bill ${bill.billId}`)
  const page = pdf.addPage([595, 842])
  const regular = await pdf.embedFont(StandardFonts.Helvetica)
  const bold = await pdf.embedFont(StandardFonts.HelveticaBold)
  const ink = rgb(0.08, 0.2, 0.21)
  const amount = value => `${bill.currency} ${value.toLocaleString('en-IN', { minimumFractionDigits: 2 })}`

  function text(value, x, y, size = 12, font = regular) {
    page.drawText(value, { x, y, size, font, color: ink })
  }
  function right(value, y, font = regular) {
    text(value, 548 - font.widthOfTextAtSize(value, 12), y, 12, font)
  }

  text('Telecom bill', 48, 770, 26, bold)
  text(bill.billId, 48, 744)
  text(`User ID: ${bill.userId}     Plan: ${bill.planId}`, 48, 702)
  text(`Billing cycle: ${cycle}`, 48, 678)
  text(`Issue date: ${issued}     Due date: ${due}`, 48, 654)
  text(`Payment status: ${bill.paymentStatus}`, 48, 630)
  text('Bill breakup', 48, 570, 17, bold)

  let y = 532
  for (const [key, label, detailKey, unit] of charges) {
    text(label, 48, y)
    const usage = bill.breakdown[detailKey]
    if (usage) text(`${usage.quantity} ${unit} × ${amount(usage.unitRate)}/${unit}`, 180, y)
    right(amount(bill.breakdown[key]), y)
    y -= 32
  }
  const { subtotal, cgst, sgst } = bill.breakdown
  if (subtotal != null) {
    const percent = rate => `${+(rate * 100).toFixed(2)}%`
    page.drawLine({ start: { x: 48, y: y + 12 }, end: { x: 548, y: y + 12 }, thickness: 0.5, color: ink })
    for (const [label, value] of [
      ['Subtotal', subtotal],
      [`CGST @ ${percent(cgst.rate)}`, cgst.amount],
      [`SGST @ ${percent(sgst.rate)}`, sgst.amount],
    ]) {
      text(label, 48, y - 8)
      right(amount(value), y - 8)
      y -= 32
    }
  }
  page.drawLine({ start: { x: 48, y }, end: { x: 548, y }, thickness: 1, color: ink })
  text('Bill total', 48, y - 26, 12, bold)
  right(amount(bill.totalAmount), y - 26, bold)
  return pdf.save()
}
