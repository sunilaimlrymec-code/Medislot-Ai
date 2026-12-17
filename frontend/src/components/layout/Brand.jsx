import { Activity } from 'lucide-react'
import { Link } from 'react-router'

export function Brand() {
  return <Link className="brand" to="/"><span className="brand-mark"><Activity size={23} aria-hidden="true" /></span><span>MediSlot <strong>AI</strong></span></Link>
}
