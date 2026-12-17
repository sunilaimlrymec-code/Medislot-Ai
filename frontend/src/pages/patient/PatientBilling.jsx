import { useCallback, useState } from 'react'
import { Receipt } from 'lucide-react'
import { useParams } from 'react-router'
import { Badge, Button, Card, EmptyState } from '../../components/common/Primitives.jsx'
import { Pagination } from '../../components/common/Pagination.jsx'
import { ReadState } from '../../components/common/ReadState.jsx'
import { usePatientPayments } from '../../context/patientPayments.js'
import { useRead } from '../../hooks/useRead.js'
import { getBill, listBills } from '../../services/billing.js'
import { visitClock, visitDate } from '../../utils/visitTime.js'

const validId = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i
const billDate = (value) => `${visitDate(value)} · ${visitClock(value)} IST`

function BillCard({ bill, detail = false }) {
  const { review } = usePatientPayments()
  return <Card as={detail ? 'article' : 'li'} className="patient-panel">
    <div className="patient-section-heading">
      <h2 className="bill-reference">{bill.invoiceNumber}</h2><Badge>{bill.status}</Badge>
    </div>
    <dl className="patient-fields">
      <div><dt>Consultation</dt><dd>{bill.currency} {Number(bill.consultationFee).toFixed(2)}</dd></div>
      <div><dt>Total</dt><dd>{bill.currency} {Number(bill.amount).toFixed(2)}</dd></div>
      <div><dt>Issued</dt><dd>{billDate(bill.createdAt)}</dd></div>
      {bill.paidAt && <div><dt>Paid</dt><dd>{billDate(bill.paidAt)}</dd></div>}
      {detail && <div><dt>Appointment reference</dt><dd>{bill.appointmentId}</dd></div>}
    </dl>
    <div className="patient-actions">
      {!detail && <Button to={`/patient/billing/${bill.id}`} variant="secondary">View bill</Button>}
      {bill.status === 'PENDING' && <Button onClick={() => review(bill)}>Pay now</Button>}
    </div>
  </Card>
}

export function PatientBilling() {
  const [page, setPage] = useState(0)
  const { revision } = usePatientPayments()
  const load = useCallback((signal) => listBills(page, signal), [page])
  const result = useRead(load, revision)
  return <div className="patient-content">
    <header><h1>My bills</h1><p className="muted">Payments in MediSlot AI are simulated.</p></header>
    <ReadState result={result} label="bills">{(data) => data.items.length ? <>
      <p className="muted">{data.totalElements} total {data.totalElements === 1 ? 'bill' : 'bills'}</p>
      <ul className="bill-list">{data.items.map((bill) => <BillCard key={bill.id} bill={bill} />)}</ul>
      <Pagination result={data} onPage={setPage} label="Bill pages" />
    </> : <EmptyState asHeading="h2" icon={Receipt} title="No bills on this page" />}</ReadState>
  </div>
}

export function PatientBillDetails() {
  const { billId } = useParams()
  const { revision } = usePatientPayments()
  const load = useCallback((signal) => getBill(billId,signal), [billId])
  const valid = validId.test(billId ?? '')
  const result = useRead(valid ? load : null, revision)
  return <div className="patient-content">
    <Button to="/patient/billing" variant="secondary" className="patient-back">Back to bills</Button>
    <h1>Bill details</h1>
    {!valid || result.error?.status === 404 ?
      <EmptyState asHeading="h2" icon={Receipt} title="Bill unavailable" /> :
      <ReadState result={result} label="bill">{(bill) => <BillCard detail bill={bill} />}</ReadState>}
  </div>
}
