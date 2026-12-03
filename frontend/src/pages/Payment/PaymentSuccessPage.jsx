import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import api from '@/services/api'
import { formatPrice } from '@/utils/formatPrice'

export default function PaymentSuccessPage() {
  const [searchParams] = useSearchParams()
  const orderId = searchParams.get('orderId')
  const queryType = searchParams.get('type')
  const [payment, setPayment] = useState(null)
  const [loading, setLoading] = useState(true)
  const [fetchError, setFetchError] = useState(null)

  useEffect(() => {
    const fetchPaymentDetails = async () => {
      if (!orderId) {
        setFetchError('Thiếu mã giao dịch để xác nhận.')
        setLoading(false)
        return
      }

      try {
        const res = await api.get(`/v1/payments/order/${encodeURIComponent(orderId)}`)
        setPayment(res.data)

        if (res.data?.status === 'SUCCESS') {
          window.dispatchEvent(new Event('pointsUpdated'))
        }
      } catch (e) {
        console.error("Lỗi khi lấy chi tiết thanh toán:", e)
        setFetchError(e.response?.data?.message || 'Không thể xác thực thông tin giao dịch từ hệ thống.')
      } finally {
        setLoading(false)
      }
    }

    fetchPaymentDetails()
  }, [orderId])

  if (loading) {
    return (
      <div className="min-h-screen flex items-center justify-center">
        <div className="animate-spin rounded-full h-12 w-12 border-b-2 border-navy"></div>
      </div>
    )
  }

  // Chỉ hiển thị trạng thái thành công khi backend xác nhận giao dịch có status === 'SUCCESS'
  if (fetchError || !payment || payment.status !== 'SUCCESS') {
    const isPending = payment?.status === 'PENDING'
    return (
      <div className="min-h-screen bg-surface-primary pt-20 pb-12 px-4">
        <div className="max-w-lg mx-auto bg-white rounded-sm shadow-card p-8 text-center border border-border-light">
          <div className={`w-20 h-20 rounded-full flex items-center justify-center mx-auto mb-6 ${isPending ? 'bg-amber-100' : 'bg-red-100'}`}>
            <span className={`material-symbols-outlined text-5xl ${isPending ? 'text-amber-600' : 'text-red-600'}`}>
              {isPending ? 'hourglass_top' : 'error'}
            </span>
          </div>

          <h1 className="text-2xl font-bold text-content-primary mb-2">
            {isPending ? 'Giao dịch đang chờ xác nhận' : 'Không thể xác nhận thanh toán'}
          </h1>
          <p className="text-content-secondary mb-6">
            {fetchError
              ? fetchError
              : isPending
                ? `Giao dịch ${payment.orderId} hiện đang ở trạng thái chờ thanh toán. Vui lòng hoàn tất thanh toán hoặc kiểm tra lại sau.`
                : `Giao dịch ${payment?.orderId || orderId || ''} hiện đang ở trạng thái "${payment?.statusDisplay || payment?.status || 'Không hợp lệ'}".`}
          </p>

          <div className="flex flex-col gap-3">
            <Link
              to="/orders"
              className="w-full bg-[#1e3a5f] text-white py-3 rounded-sm font-bold hover:bg-opacity-90 transition-all shadow-sm"
            >
              Kiểm tra đơn hàng của tôi
            </Link>
            <Link to="/" className="text-sm text-content-secondary hover:text-navy transition-colors">
              Quay về trang chủ
            </Link>
          </div>
        </div>
      </div>
    )
  }

  const effectiveType = payment.type || queryType
  const isService = effectiveType === 'PRIORITY_PACKAGE' || effectiveType === 'INSPECTION_FEE'

  return (
    <div className="min-h-screen bg-surface-primary pt-20 pb-12 px-4">
      <div className="max-w-lg mx-auto bg-white rounded-sm shadow-card p-8 text-center border border-border-light">
        <div className="w-20 h-20 bg-green-100 rounded-full flex items-center justify-center mx-auto mb-6">
          <span className="material-symbols-outlined text-green-600 text-5xl">check_circle</span>
        </div>

        <h1 className="text-2xl font-bold text-content-primary mb-2">Thanh toán thành công!</h1>
        <p className="text-content-secondary mb-8">
          {isService
            ? 'Dịch vụ của bạn đã được kích hoạt thành công. Cảm ơn bạn đã sử dụng CycleMart!'
            : 'Đơn hàng của bạn đã được thanh toán và tiền được giữ an toàn trong hệ thống escrow.'}
        </p>

        <div className="bg-surface-secondary rounded-sm p-5 mb-8 text-left border border-border-light">
          <div className="flex justify-between mb-3 text-sm">
            <span className="text-content-secondary">Mã giao dịch:</span>
            <span className="font-mono font-bold text-navy">{payment.orderId}</span>
          </div>

          <div className="flex justify-between mb-3 text-sm">
            <span className="text-content-secondary">Số tiền thanh toán:</span>
            <span className="font-bold text-[#ff6b35]">
              {formatPrice(payment.amount || 0)}
            </span>
          </div>

          <div className="flex justify-between text-sm">
            <span className="text-content-secondary">Nội dung:</span>
            <span className="font-medium text-content-primary italic">
              {isService ? 'Thanh toán dịch vụ tin đăng' : 'Thanh toán đơn mua xe'}
            </span>
          </div>

          {payment.pointsEarned > 0 && (
            <div className="flex justify-between text-sm pt-3 border-t border-border-light mt-3">
              <span className="text-content-secondary">Điểm thưởng:</span>
              <span className="font-bold text-orange flex items-center gap-1">
                <span className="material-symbols-outlined text-[1rem]" style={{ fontVariationSettings: "'FILL' 1" }}>stars</span>
                +{payment.pointsEarned} điểm
              </span>
            </div>
          )}
        </div>

        <div className="flex flex-col gap-3">
          {isService ? (
            <Link
              to="/my-listings"
              className="w-full bg-[#1e3a5f] text-white py-3 rounded-sm font-bold hover:bg-opacity-90 transition-all shadow-sm"
            >
              Về quản lý tin đăng
            </Link>
          ) : (
            <Link
              to="/orders"
              className="w-full bg-[#1e3a5f] text-white py-3 rounded-sm font-bold hover:bg-opacity-90 transition-all shadow-sm"
            >
              Xem đơn mua của tôi
            </Link>
          )}

          <Link to="/" className="text-sm text-content-secondary hover:text-navy transition-colors">
            Quay về trang chủ
          </Link>
        </div>
      </div>
    </div>
  )
}
