import { useEffect, useRef } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import api from '@/services/api'

export default function PaymentCallbackPage() {
  const navigate = useNavigate()
  const [searchParams] = useSearchParams()

  // Dùng useRef để tránh việc useEffect bị gọi 2 lần trong React Strict Mode
  const hasProcessed = useRef(false)

  useEffect(() => {
    if (hasProcessed.current) return
    hasProcessed.current = true

    const handleCallback = async () => {
      const params = Object.fromEntries(searchParams)
      try {
        const response = await api.get('/v1/payments/vnpay/return', { params })
        const data = response.data || {}
        const paymentType = data.type || 'OTHER'

        if (data.success && data.status === 'SUCCESS') {
          navigate(`/payment-success?orderId=${encodeURIComponent(params.vnp_TxnRef || '')}&type=${encodeURIComponent(paymentType)}`)
        } else {
          const reason = data.message || `Giao dịch thất bại (Mã: ${params.vnp_ResponseCode || 'UNKNOWN'})`
          navigate(`/payment-failure?orderId=${encodeURIComponent(params.vnp_TxnRef || '')}&type=${encodeURIComponent(paymentType)}&reason=${encodeURIComponent(reason)}`)
        }
      } catch (error) {
        console.error('Callback error:', error)
        const errorMsg = error.response?.data?.message || error.message || 'Lỗi xác thực kết quả thanh toán'
        navigate(`/payment-failure?orderId=${encodeURIComponent(params.vnp_TxnRef || '')}&reason=${encodeURIComponent(errorMsg)}`)
      }
    }

    if (searchParams.toString()) {
      handleCallback()
    } else {
      navigate('/')
    }
  }, [searchParams, navigate])

  return (
    <div className="min-h-screen bg-surface-primary flex items-center justify-center">
      <div className="text-center">
        <div className="w-16 h-16 border-4 border-navy/20 border-t-navy rounded-full animate-spin mx-auto mb-4"></div>
        <p className="text-content-secondary font-medium italic">Đang xác thực giao dịch với hệ thống VNPay...</p>
      </div>
    </div>
  )
}
