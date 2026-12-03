import { useEffect, useState } from 'react';
import { useParams, useNavigate, Link } from 'react-router-dom';
import { formatPrice } from '@/utils/formatPrice';
import { bikePostService } from '@/services/bikePost';
import { useAuth } from '@/hooks/useAuth';
import api from '@/services/api';
import { cn } from '@/utils/cn';
import { toast } from '@/utils/toast';

// DỮ LIỆU HÀNH CHÍNH TP.HỒ CHÍ MINH
const HCM_DATA = {
  "Thành phố Thủ Đức": [
    "Phường An Khánh", "Phường An Lợi Đông", "Phường An Phú", "Phường Bình Chiểu", "Phường Bình Thọ",
    "Phường Bình Trưng Đông", "Phường Bình Trưng Tây", "Phường Cát Lái", "Phường Hiệp Bình Chánh",
    "Phường Hiệp Bình Phước", "Phường Hiệp Phú", "Phường Linh Chiểu", "Phường Linh Đông", "Phường Linh Tây",
    "Phường Linh Trung", "Phường Linh Xuân", "Phường Long Bình", "Phường Long Phước", "Phường Long Thạnh Mỹ",
    "Phường Long Trường", "Phường Phú Hữu", "Phường Phước Bình", "Phường Phước Long A", "Phường Phước Long B",
    "Phường Tam Bình", "Phường Tam Phú", "Phường Tăng Nhơn Phú A", "Phường Tăng Nhơn Phú B", "Phường Thạnh Mỹ Lợi",
    "Phường Thảo Điền", "Phường Thủ Thiêm", "Phường Trường Thạnh", "Phường Trường Thọ"
  ],
  "Quận 1": [
    "Phường Bến Nghé", "Phường Bến Thành", "Phường Cô Giang", "Phường Cầu Kho", "Phường Cầu Ông Lãnh",
    "Phường Đa Kao", "Phường Nguyễn Cư Trinh", "Phường Nguyễn Thái Bình", "Phường Phạm Ngũ Lão", "Phường Tân Định"
  ],
  "Quận 3": [
    "Phường Võ Thị Sáu", "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14"
  ],
  "Quận 4": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 6", "Phường 8", "Phường 9", "Phường 10", "Phường 13", "Phường 14", "Phường 15", "Phường 16", "Phường 18"
  ],
  "Quận 5": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14"
  ],
  "Quận 6": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14"
  ],
  "Quận 7": [
    "Phường Bình Thuận", "Phường Phú Mỹ", "Phường Phú Thuận", "Phường Tân Hưng", "Phường Tân Kiểng", "Phường Tân Phong", "Phường Tân Phú", "Phường Tân Quy", "Phường Tân Thuận Đông", "Phường Tân Thuận Tây"
  ],
  "Quận 8": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14", "Phường 15", "Phường 16"
  ],
  "Quận 10": [
    "Phường 1", "Phường 2", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14", "Phường 15"
  ],
  "Quận 11": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14", "Phường 15", "Phường 16"
  ],
  "Quận 12": [
    "Phường An Phú Đông", "Phường Đông Hưng Thuận", "Phường Hiệp Thành", "Phường Tân Chánh Hiệp", "Phường Tân Hưng Thuận", "Phường Tân Thới Hiệp", "Phường Tân Thới Nhất", "Phường Thạnh Lộc", "Phường Thạnh Xuân", "Phường Thới An", "Phường Trung Mỹ Tây"
  ],
  "Quận Bình Tân": [
    "Phường An Lạc", "Phường An Lạc A", "Phường Bình Hưng Hòa", "Phường Bình Hưng Hòa A", "Phường Bình Hưng Hòa B", "Phường Bình Trị Đông", "Phường Bình Trị Đông A", "Phường Bình Trị Đông B", "Phường Tân Tạo", "Phường Tân Tạo A"
  ],
  "Quận Bình Thạnh": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 5", "Phường 6", "Phường 7", "Phường 11", "Phường 12", "Phường 13", "Phường 14", "Phường 15", "Phường 17", "Phường 19", "Phường 21", "Phường 22", "Phường 24", "Phường 25", "Phường 26", "Phường 27", "Phường 28"
  ],
  "Quận Gò Vấp": [
    "Phường 1", "Phường 3", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14", "Phường 15", "Phường 16", "Phường 17"
  ],
  "Quận Phú Nhuận": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 13", "Phường 15", "Phường 17"
  ],
  "Quận Tân Bình": [
    "Phường 1", "Phường 2", "Phường 3", "Phường 4", "Phường 5", "Phường 6", "Phường 7", "Phường 8", "Phường 9", "Phường 10", "Phường 11", "Phường 12", "Phường 13", "Phường 14", "Phường 15"
  ],
  "Quận Tân Phú": [
    "Phường Hiệp Tân", "Phường Hòa Thạnh", "Phường Phú Thạnh", "Phường Phú Thọ Hòa", "Phường Phú Trung", "Phường Sơn Kỳ", "Phường Tân Quý", "Phường Tân Sơn Nhì", "Phường Tân Thành", "Phường Tân Thới Hòa", "Phường Tây Thạnh"
  ],
  "Huyện Bình Chánh": [
    "Thị trấn Tân Túc", "Xã An Phú Tây", "Xã Bình Chánh", "Xã Bình Hưng", "Xã Bình Lợi", "Xã Đa Phước", "Xã Hưng Long", "Xã Lê Minh Xuân", "Xã Phạm Văn Hai", "Xã Phong Phú", "Xã Quy Đức", "Xã Tân Kiên", "Xã Tân Nhựt", "Xã Tân Quý Tây", "Xã Vĩnh Lộc A", "Xã Vĩnh Lộc B"
  ],
  "Huyện Cần Giờ": [
    "Thị trấn Cần Thạnh", "Xã An Thới Đông", "Xã Bình Khánh", "Xã Long Hòa", "Xã Lý Nhơn", "Xã Tam Thôn Hiệp", "Xã Thạnh An"
  ],
  "Huyện Củ Chi": [
    "Thị trấn Củ Chi", "Xã An Nhơn Tây", "Xã An Phú", "Xã Bình Mỹ", "Xã Hòa Phú", "Xã Nhuận Đức", "Xã Phạm Văn Cội", "Xã Phú Hòa Đông", "Xã Phú Mỹ Hưng", "Xã Phước Hiệp", "Xã Phước Thạnh", "Xã Phước Vĩnh An", "Xã Tân An Hội", "Xã Tân Phú Trung", "Xã Tân Thạnh Đông", "Xã Tân Thạnh Tây", "Xã Tân Thông Hội", "Xã Thái Mỹ", "Xã Trung An", "Xã Trung Lập Hạ", "Xã Trung Lập Thượng"
  ],
  "Huyện Hóc Môn": [
    "Thị trấn Hóc Môn", "Xã Bà Điểm", "Xã Đông Thạnh", "Xã Nhị Bình", "Xã Tân Hiệp", "Xã Tân Thới Nhì", "Xã Tân Xuân", "Xã Thới Tam Thôn", "Xã Trung Chánh", "Xã Xuân Thới Đông", "Xã Xuân Thới Sơn", "Xã Xuân Thới Thượng"
  ],
  "Huyện Nhà Bè": [
    "Thị trấn Nhà Bè", "Xã Hiệp Phước", "Xã Long Thới", "Xã Nhơn Đức", "Xã Phước Kiển", "Xã Phước Lộc", "Xã Phú Xuân"
  ]
};

const VIETNAM_PROVINCES = [
  "TP. Hồ Chí Minh", "Hà Nội", "Đà Nẵng", "Hải Phòng", "Cần Thơ",
  "An Giang", "Bà Rịa - Vũng Tàu", "Bắc Giang", "Bắc Kạn", "Bạc Liêu",
  "Bắc Ninh", "Bến Tre", "Bình Định", "Bình Dương", "Bình Phước",
  "Bình Thuận", "Cà Mau", "Cao Bằng", "Đắk Lắk", "Đắk Nông",
  "Điện Biên", "Đồng Nai", "Đồng Tháp", "Gia Lai", "Hà Giang",
  "Hà Nam", "Hà Tĩnh", "Hải Dương", "Hậu Giang", "Hòa Bình",
  "Hưng Yên", "Khánh Hòa", "Kiên Giang", "Kon Tum", "Lai Châu",
  "Lâm Đồng", "Lạng Sơn", "Lào Cai", "Long An", "Nam Định",
  "Nghệ An", "Ninh Bình", "Ninh Thuận", "Phú Thọ", "Phú Yên",
  "Quảng Bình", "Quảng Nam", "Quảng Ngãi", "Quảng Ninh", "Quảng Trị",
  "Sóc Trăng", "Sơn La", "Tây Ninh", "Thái Bình", "Thái Nguyên",
  "Thanh Hóa", "Thừa Thiên Huế", "Tiền Giang", "Trà Vinh", "Tuyên Quang",
  "Vĩnh Long", "Vĩnh Phúc", "Yên Bái"
];

const hasPassedInspection = (bike) => (
  bike?.isVerified === true ||
  bike?.isVerified === 'true' ||
  bike?.isInspected === true ||
  bike?.isInspected === 'true' ||
  bike?.inspectionStatus === 'PASSED'
);

export default function CheckoutPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const { user, isAuthenticated, isLoading } = useAuth();
  const [bike, setBike] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(null);

  const platformFee = 0;

  // Tách địa chỉ giao hàng toàn quốc
  const [city, setCity] = useState("TP. Hồ Chí Minh");
  const [district, setDistrict] = useState("");
  const [ward, setWard] = useState("");
  const [street, setStreet] = useState("");

  const [form, setForm] = useState({
    name: '',
    phone: '',
    note: ''
  });

  const [isProcessing, setIsProcessing] = useState(false);
  const [paymentResponse, setPaymentResponse] = useState(null);

  const [showPaymentOptions, setShowPaymentOptions] = useState(false);
  const [showDisputeWarning, setShowDisputeWarning] = useState(false);
  const [showCODConfirm, setShowCODConfirm] = useState(false);

  const isHCM = city === "TP. Hồ Chí Minh";

  // Redirect nếu chưa login
  useEffect(() => {
    if (!isLoading && !isAuthenticated) {
      navigate('/login?redirect=' + encodeURIComponent(`/checkout/${id}`));
    }
  }, [isAuthenticated, isLoading, navigate, id]);

  // Fetch thông tin xe
  useEffect(() => {
    const fetchBike = async () => {
      if (!id || id === 'undefined') {
        setError('Mã xe không hợp lệ. Vui lòng quay lại danh sách xe.');
        setLoading(false);
        return;
      }

      try {
        const data = await bikePostService.getById(id);
        const bikeData = data?.result || data?.data || data;
        setBike(bikeData);

        if (user) {
          setForm(prev => ({
            ...prev,
            name: user.fullName || '',
            phone: user.phone || ''
          }));
        }
      } catch {
        setError('Không thể tải thông tin xe');
      } finally {
        setLoading(false);
      }
    };
    fetchBike();
  }, [id, user]);

  // Reset quận & phường khi đổi tỉnh/thành phố
  const handleCityChange = (newCity) => {
    setCity(newCity);
    setDistrict("");
    setWard("");
  };

  // Reset phường khi đổi quận tại TP.HCM
  const handleDistrictChange = (newDistrict) => {
    setDistrict(newDistrict);
    if (isHCM) {
      setWard("");
    }
  };

  const handlePayment = async (e) => {
    e.preventDefault();

    if (!city || !district.trim() || !ward.trim() || !street.trim()) {
      toast.warning("Vui lòng nhập đầy đủ thông tin địa chỉ giao hàng");
      return;
    }
    if (!form.name.trim() || !form.phone.trim()) {
      toast.warning("Vui lòng nhập Họ tên và Số điện thoại.");
      return;
    }

    if (isBikeVerified) {
      setShowDisputeWarning(true);
    } else {
      setShowCODConfirm(true);
    }
  };

  const proceedWithCOD = async () => {
    setShowCODConfirm(false);
    setIsProcessing(true);
    try {
      const fullAddress = `${street.trim()}, ${ward.trim()}, ${district.trim()}, ${city}`;
      await api.post('/v1/payments/direct', null, {
        params: {
          bikePostId: bike.id,
          address: fullAddress,
          description: `Đặt hàng COD: ${bike.title} - SĐT: ${form.phone}`
        }
      });
      toast.success("Đã gửi yêu cầu đặt hàng! Seller sẽ xác nhận trong vòng 24 giờ.");
      navigate('/orders');
    } catch (err) {
      toast.error(err.response?.data?.message || "Gửi yêu cầu thất bại, vui lòng thử lại.");
    } finally {
      setIsProcessing(false);
    }
  };

  const proceedWithPayment = async () => {
    setShowDisputeWarning(false);
    setIsProcessing(true);

    try {
      const fullAddress = `${street.trim()}, ${ward.trim()}, ${district.trim()}, ${city}`;

      const payload = {
        type: 'ORDER_PAYMENT',
        referenceId: bike.id,
        bikePostId: bike.id,
        address: fullAddress,
        phone: form.phone,
        name: form.name,
        description: `Thanh toán mua xe: ${bike.title}`
      };

      const response = await api.post('/v1/payments/create', payload);

      if (response.data?.success) {
        setPaymentResponse(response.data);
        setShowPaymentOptions(true);
      } else {
        throw new Error(response.data?.message || 'Lỗi tạo thanh toán từ Server');
      }
    } catch (err) {
      console.error("Lỗi tạo thanh toán:", err.response?.data);
      const errorDetail = err.response?.data?.message || JSON.stringify(err.response?.data?.errors) || err.message;
      toast.error(`Thanh toán thất bại: ${errorDetail}`);
    } finally {
      setIsProcessing(false);
    }
  };

  // Chỉ gọi endpoint mock khi backend bật app.payment.mock=true
  const handleMockPayment = async (responseCode) => {
    try {
      setIsProcessing(true);
      const res = await api.post(`/v1/payments/${paymentResponse.orderId}/mock`, null, {
        params: { responseCode }
      });

      if (res.data?.success && res.data?.status === 'SUCCESS') {
        navigate(`/payment-success?orderId=${paymentResponse.orderId}&type=ORDER_PAYMENT`);
      } else {
        navigate(`/payment-failure?orderId=${paymentResponse.orderId}&bikeId=${bike.id}&reason=${encodeURIComponent('Giao dịch không thành công (Chế độ giả lập)')}`);
      }
    } catch (err) {
      toast.error(err.response?.data?.message || ('Lỗi giả lập thanh toán: ' + err.message));
    } finally {
      setIsProcessing(false);
    }
  };

  if (loading) return <div className="py-20 text-center">Đang tải...</div>;
  if (error || !bike) return (
    <div className="py-20 text-center flex flex-col items-center justify-center">
      <span className="material-symbols-outlined text-error text-[4rem] mb-4">error</span>
      <p className="text-content-secondary font-medium mb-4">{error || 'Không tìm thấy thông tin xe'}</p>
      <Link to="/browse">
        <button className="px-6 py-2 bg-navy text-white rounded-sm">Quay lại danh sách</button>
      </Link>
    </div>
  );

  const isBikeVerified = hasPassedInspection(bike);

  return (
    <div className="max-w-6xl mx-auto px-4 py-8">
      <h1 className="text-2xl font-bold text-content-primary mb-8">Thanh toán đơn hàng</h1>

      <div className="grid grid-cols-1 lg:grid-cols-3 gap-8">
        {/* CỘT TRÁI: THÔNG TIN GIAO HÀNG */}
        <div className="lg:col-span-2 space-y-6">
          <div className="bg-white p-6 rounded-sm border border-border-light shadow-card">
            <h2 className="text-lg font-bold text-content-primary mb-6 flex items-center gap-2">
              <span className="material-symbols-outlined text-navy">local_shipping</span>
              Thông tin giao hàng
            </h2>

            <form id="checkout-form" onSubmit={handlePayment} className="space-y-4">
              <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                <div>
                  <label className="block text-xs font-bold text-content-secondary uppercase mb-1">Họ tên người nhận</label>
                  <input
                    type="text"
                    required
                    className="w-full px-4 py-2.5 bg-surface border border-border-light rounded-sm focus:border-navy outline-none"
                    value={form.name}
                    onChange={(e) => setForm({ ...form, name: e.target.value })}
                  />
                </div>
                <div>
                  <label className="block text-xs font-bold text-content-secondary uppercase mb-1">Số điện thoại</label>
                  <input
                    type="tel"
                    required
                    className="w-full px-4 py-2.5 bg-surface border border-border-light rounded-sm focus:border-navy outline-none"
                    value={form.phone}
                    onChange={(e) => setForm({ ...form, phone: e.target.value })}
                  />
                </div>
              </div>

              {/* PHẦN ĐỊA CHỈ TOÀN QUỐC */}
              <div className="space-y-4 pt-2">
                <p className="text-sm font-bold text-navy flex items-center gap-1">
                  <span className="material-symbols-outlined text-[1.2rem]">location_on</span>
                  Địa chỉ nhận hàng (Giao hàng toàn quốc)
                </p>

                <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                  {/* Tỉnh / Thành phố */}
                  <div>
                    <label className="block text-[11px] font-bold text-content-secondary uppercase mb-1">Tỉnh/Thành phố *</label>
                    <select
                      required
                      className="w-full px-4 py-2.5 bg-white border border-border-light rounded-sm focus:border-navy outline-none transition-all"
                      value={city}
                      onChange={(e) => handleCityChange(e.target.value)}
                    >
                      {VIETNAM_PROVINCES.map(p => <option key={p} value={p}>{p}</option>)}
                    </select>
                  </div>

                  {/* Quận/Huyện */}
                  <div>
                    <label className="block text-[11px] font-bold text-content-secondary uppercase mb-1">Quận/Huyện *</label>
                    {isHCM ? (
                      <select
                        required
                        className="w-full px-4 py-2.5 bg-white border border-border-light rounded-sm focus:border-navy outline-none transition-all"
                        value={district}
                        onChange={(e) => handleDistrictChange(e.target.value)}
                      >
                        <option value="">-- Chọn Quận/Huyện --</option>
                        {Object.keys(HCM_DATA).map(d => <option key={d} value={d}>{d}</option>)}
                      </select>
                    ) : (
                      <input
                        type="text"
                        required
                        placeholder="VD: Quận Hoàn Kiếm / Huyện..."
                        className="w-full px-4 py-2.5 bg-white border border-border-light rounded-sm focus:border-navy outline-none"
                        value={district}
                        onChange={(e) => handleDistrictChange(e.target.value)}
                      />
                    )}
                  </div>

                  {/* Phường/Xã */}
                  <div>
                    <label className="block text-[11px] font-bold text-content-secondary uppercase mb-1">Phường/Xã *</label>
                    {isHCM ? (
                      <select
                        required
                        disabled={!district}
                        className={cn(
                          "w-full px-4 py-2.5 border rounded-sm outline-none transition-all",
                          district ? "bg-white border-border-light focus:border-navy" : "bg-gray-50 border-gray-200 cursor-not-allowed"
                        )}
                        value={ward}
                        onChange={(e) => setWard(e.target.value)}
                      >
                        <option value="">-- Chọn Phường/Xã --</option>
                        {district && HCM_DATA[district]?.map(w => <option key={w} value={w}>{w}</option>)}
                      </select>
                    ) : (
                      <input
                        type="text"
                        required
                        placeholder="VD: Phường Hàng Trống"
                        className="w-full px-4 py-2.5 bg-white border border-border-light rounded-sm focus:border-navy outline-none"
                        value={ward}
                        onChange={(e) => setWard(e.target.value)}
                      />
                    )}
                  </div>

                  {/* Số nhà / Tên đường */}
                  <div>
                    <label className="block text-[11px] font-bold text-content-secondary uppercase mb-1">Số nhà, tên đường *</label>
                    <input
                      type="text"
                      required
                      placeholder="VD: 123 Lê Lợi"
                      className="w-full px-4 py-2.5 bg-white border border-border-light rounded-sm focus:border-navy outline-none"
                      value={street}
                      onChange={(e) => setStreet(e.target.value)}
                    />
                  </div>
                </div>
              </div>

              <div>
                <label className="block text-xs font-bold text-content-secondary uppercase mb-1">Ghi chú (không bắt buộc)</label>
                <textarea
                  className="w-full px-4 py-2.5 bg-surface border border-border-light rounded-sm focus:border-navy outline-none h-24 resize-none"
                  value={form.note}
                  onChange={(e) => setForm({ ...form, note: e.target.value })}
                  placeholder="Ví dụ: Giao vào giờ hành chính..."
                ></textarea>
              </div>
            </form>
          </div>
        </div>

        {/* CỘT PHẢI: TÓM TẮT ĐƠN HÀNG */}
        <div className="space-y-6">
          <div className="bg-white p-6 rounded-sm border border-border-light shadow-card sticky top-24">
            <h2 className="text-lg font-bold text-content-primary mb-4">Tóm tắt đơn hàng</h2>

            <div className="flex gap-4 pb-4 border-b border-border-light mb-4">
              <div className="w-16 h-16 bg-surface rounded-sm overflow-hidden flex-shrink-0">
                <img
                  src={bike.images?.[0] || 'https://via.placeholder.com/150'}
                  alt={bike.title}
                  className="w-full h-full object-cover"
                />
              </div>
              <div className="flex-1 min-w-0">
                <h3 className="text-sm font-bold text-content-primary line-clamp-2">{bike.title}</h3>
                <p className="text-sm text-orange font-black mt-1">{formatPrice(bike.price)}</p>
              </div>
            </div>

            <div className="space-y-3 mb-6">
              <div className="flex justify-between text-sm text-content-secondary">
                <span>Giá xe</span>
                <span>{formatPrice(bike.price)}</span>
              </div>
              <div className="flex justify-between text-sm text-content-secondary">
                <span>Phí nền tảng</span>
                <span className="text-green font-bold">Miễn phí</span>
              </div>
              <div className="pt-3 border-t border-border-light flex justify-between items-center">
                <span className="font-bold text-content-primary">Tổng cộng</span>
                <span className="text-xl font-black text-navy">{formatPrice(bike.price + platformFee)}</span>
              </div>
            </div>

            {/* BADGE PHƯƠNG THỨC THANH TOÁN */}
            {isBikeVerified ? (
              <div className="mb-3 p-3 bg-navy/5 rounded-sm flex items-start gap-3 border border-navy/10">
                <span className="material-symbols-outlined text-navy text-[1.2rem] flex-shrink-0">verified_user</span>
                <p className="text-[11px] text-content-secondary leading-relaxed">
                  Xe đã kiểm định — thanh toán <strong>online qua VNPay</strong>. Tiền được CycleMart giữ escrow, chỉ chuyển cho seller sau khi bạn nhận hàng.
                </p>
              </div>
            ) : (
              <div className="mb-3 p-3 bg-amber-50 rounded-sm flex items-start gap-3 border border-amber-200">
                <span className="material-symbols-outlined text-amber-600 text-[1.2rem] flex-shrink-0">payments</span>
                <p className="text-[11px] text-amber-800 leading-relaxed">
                  Xe chưa kiểm định — chỉ hỗ trợ <strong>thanh toán khi nhận hàng (COD)</strong>. Bạn trả tiền mặt trực tiếp cho seller khi nhận xe. CycleMart không giữ escrow và không giải quyết tranh chấp cho đơn này.
                </p>
              </div>
            )}

            {/* NÚT THANH TOÁN */}
            <button
              type="submit"
              form="checkout-form"
              disabled={isProcessing}
              className={cn(
                "w-full py-4 rounded-sm font-bold text-white transition-all flex items-center justify-center gap-2",
                isProcessing
                  ? "bg-gray-400 cursor-not-allowed"
                  : isBikeVerified
                    ? "bg-[#ff6b35] hover:bg-[#e65a2b] shadow-lg shadow-orange/20"
                    : "bg-amber-500 hover:bg-amber-600 shadow-lg shadow-amber-500/20"
              )}
            >
              {isProcessing ? (
                <>
                  <div className="w-5 h-5 border-2 border-white/30 border-t-white rounded-full animate-spin"></div>
                  ĐANG XỬ LÝ...
                </>
              ) : isBikeVerified ? (
                <>
                  <span className="material-symbols-outlined">payments</span>
                  THANH TOÁN NGAY
                </>
              ) : (
                <>
                  <span className="material-symbols-outlined">local_shipping</span>
                  ĐẶT HÀNG - THANH TOÁN KHI NHẬN
                </>
              )}
            </button>
          </div>
        </div>
      </div>

      {/* MODAL CẢNH BÁO TRANH CHẤP */}
      {showDisputeWarning && (
        <div className="fixed inset-0 bg-black/70 backdrop-blur-sm z-50 flex items-center justify-center p-4">
          <div className="bg-white rounded-lg shadow-2xl max-w-md w-full overflow-hidden animate-in fade-in zoom-in duration-300">
            <div className="bg-error p-4 text-white flex items-center gap-3">
              <span className="material-symbols-outlined text-[2rem]">warning</span>
              <h3 className="font-bold text-lg">⚠️ Cảnh báo quan trọng</h3>
            </div>

            <div className="p-6 space-y-4">
              <div className="bg-warning/10 border-l-4 border-warning p-4 rounded">
                <p className="text-sm text-content-primary leading-relaxed font-medium">
                  Hệ thống <strong className="text-error">KHÔNG giải quyết</strong> các vấn đề tranh chấp nếu đơn hàng không bị lỗi từ phía nền tảng.
                </p>
              </div>

              <div className="space-y-2 text-sm text-content-secondary">
                <p className="flex items-start gap-2">
                  <span className="material-symbols-outlined text-[1rem] text-error mt-0.5">close</span>
                  <span>Không hoàn tiền nếu người mua cố ý khiếu nại sai</span>
                </p>
                <p className="flex items-start gap-2">
                  <span className="material-symbols-outlined text-[1rem] text-error mt-0.5">close</span>
                  <span>Không hoàn tiền nếu người mua thay đổi ý định</span>
                </p>
                <p className="flex items-start gap-2">
                  <span className="material-symbols-outlined text-[1rem] text-error mt-0.5">close</span>
                  <span>Không hoàn tiền nếu tranh chấp không có bằng chứng rõ ràng</span>
                </p>
              </div>

              <div className="bg-navy/5 border border-navy/20 p-4 rounded">
                <p className="text-xs text-content-primary leading-relaxed">
                  <strong className="text-navy">💡 Khuyến nghị:</strong> Vui lòng kiểm tra kỹ thông tin xe, liên hệ người bán và yêu cầu kiểm định trước khi thanh toán để đảm bảo an toàn.
                </p>
              </div>

              <div className="flex gap-3 pt-2">
                <button
                  onClick={() => setShowDisputeWarning(false)}
                  className="flex-1 py-3 bg-surface-secondary hover:bg-surface-tertiary text-content-primary font-bold rounded-lg transition-colors border border-border-light"
                >
                  Hủy
                </button>
                <button
                  onClick={proceedWithPayment}
                  className="flex-1 py-3 bg-error hover:bg-error/90 text-white font-bold rounded-lg transition-colors flex items-center justify-center gap-2"
                >
                  <span className="material-symbols-outlined text-[1.1rem]">check_circle</span>
                  Tôi đã hiểu
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* MODAL XÁC NHẬN ĐẶT HÀNG COD */}
      {showCODConfirm && (
        <div className="fixed inset-0 bg-black/70 backdrop-blur-sm z-50 flex items-center justify-center p-4">
          <div className="bg-white rounded-lg shadow-2xl max-w-md w-full overflow-hidden animate-in fade-in zoom-in duration-300">
            <div className="bg-amber-500 p-4 text-white flex items-center gap-3">
              <span className="material-symbols-outlined text-[2rem]">local_shipping</span>
              <h3 className="font-bold text-lg">Xác nhận đặt hàng COD</h3>
            </div>
            <div className="p-6 space-y-4">
              <div className="bg-amber-50 border border-amber-200 rounded p-4 space-y-2 text-sm text-amber-900">
                <p className="flex items-start gap-2">
                  <span className="material-symbols-outlined text-[1rem] mt-0.5">info</span>
                  <span>Yêu cầu sẽ được gửi tới seller. Seller có <strong>24 giờ</strong> để xác nhận hoặc từ chối.</span>
                </p>
                <p className="flex items-start gap-2">
                  <span className="material-symbols-outlined text-[1rem] mt-0.5">payments</span>
                  <span>Bạn thanh toán <strong>{formatPrice(bike.price)}</strong> bằng <strong>tiền mặt</strong> trực tiếp cho seller khi nhận xe.</span>
                </p>
                <p className="flex items-start gap-2">
                  <span className="material-symbols-outlined text-[1rem] mt-0.5">warning</span>
                  <span>CycleMart <strong>không giữ escrow</strong> và không giải quyết tranh chấp cho đơn hàng này.</span>
                </p>
              </div>
              <div className="flex gap-3 pt-2">
                <button
                  onClick={() => setShowCODConfirm(false)}
                  className="flex-1 py-3 bg-surface-secondary hover:bg-surface-tertiary text-content-primary font-bold rounded-lg transition-colors border border-border-light"
                >
                  Hủy
                </button>
                <button
                  onClick={proceedWithCOD}
                  className="flex-1 py-3 bg-amber-500 hover:bg-amber-600 text-white font-bold rounded-lg transition-colors flex items-center justify-center gap-2"
                >
                  <span className="material-symbols-outlined text-[1.1rem]">check_circle</span>
                  Gửi yêu cầu
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* MODAL LỰA CHỌN PHƯƠNG THỨC THANH TOÁN */}
      {showPaymentOptions && paymentResponse && (
        <div className="fixed inset-0 bg-black/60 backdrop-blur-sm z-[100] flex items-center justify-center p-4">
          <div className="bg-white rounded-lg shadow-2xl max-w-md w-full overflow-hidden animate-in fade-in zoom-in duration-300">
            <div className="bg-navy p-4 text-white flex justify-between items-center">
              <h3 className="font-bold flex items-center gap-2">
                <span className="material-symbols-outlined">payments</span>
                Thanh toán đơn hàng
              </h3>
              <button onClick={() => setShowPaymentOptions(false)} className="hover:rotate-90 transition-transform">
                <span className="material-symbols-outlined">close</span>
              </button>
            </div>

            <div className="p-6 text-center space-y-5">
              <div className="space-y-1">
                <p className="text-xs text-content-tertiary uppercase font-bold tracking-widest">Số tiền cần thanh toán</p>
                <p className="text-3xl font-black text-[#ff6b35]">{formatPrice(paymentResponse.amount)}</p>
                <p className="text-xs text-content-secondary mt-1">Mã đơn: {paymentResponse.orderId}</p>
              </div>

              <div className="space-y-3">
                {/* Nút thanh toán thật VNPay */}
                <button
                  onClick={() => window.location.href = paymentResponse.paymentUrl}
                  className="w-full py-3.5 bg-[#005BAA] hover:bg-[#004A8B] text-white font-bold rounded-lg transition-colors flex items-center justify-center gap-2 shadow-md"
                >
                  <span className="material-symbols-outlined text-[1.2rem]">account_balance</span>
                  Thanh toán qua VNPay
                </button>

                {paymentResponse.mockEnabled && (
                  <>
                    <div className="relative py-2">
                      <div className="absolute inset-0 flex items-center"><div className="w-full border-t border-border-light"></div></div>
                      <div className="relative flex justify-center"><span className="bg-white px-3 text-[10px] text-content-tertiary font-bold uppercase tracking-wider">Khu vực Test (Dev Mock Mode)</span></div>
                    </div>

                    <button
                      onClick={() => handleMockPayment('00')}
                      disabled={isProcessing}
                      className="w-full py-3 bg-[#10b981] hover:bg-[#059669] text-white font-bold rounded-lg transition-colors flex items-center justify-center gap-2 shadow-sm"
                    >
                      <span className="material-symbols-outlined text-[1.2rem]">check_circle</span>
                      Giả lập Thành công (00)
                    </button>

                    <button
                      onClick={() => handleMockPayment('24')}
                      disabled={isProcessing}
                      className="w-full py-3 bg-[#ef4444] hover:bg-[#dc2626] text-white font-bold rounded-lg transition-colors flex items-center justify-center gap-2 shadow-sm"
                    >
                      <span className="material-symbols-outlined text-[1.2rem]">cancel</span>
                      Giả lập Thất bại (24)
                    </button>
                  </>
                )}
              </div>

              <button
                onClick={() => {
                  setShowPaymentOptions(false);
                  setPaymentResponse(null);
                  setIsProcessing(false);
                }}
                className="text-sm font-semibold text-content-secondary hover:text-navy underline mt-4 inline-block"
              >
                Hủy giao dịch
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
