package com.scigraphrag.core.modules.billing.mapper;

import com.scigraphrag.core.config.mapping.CoreMapperConfig;
import com.scigraphrag.core.modules.billing.dto.request.CreateCheckoutRequest;
import com.scigraphrag.core.modules.billing.dto.response.CreditLedgerEntryResponse;
import com.scigraphrag.core.modules.billing.dto.response.CreditLedgerPageResponse;
import com.scigraphrag.core.modules.billing.dto.response.CreditPageMetadataResponse;
import com.scigraphrag.core.modules.billing.dto.response.CreditWalletResponse;
import com.scigraphrag.core.modules.billing.dto.response.PaymentResponse;
import com.scigraphrag.core.modules.billing.dto.response.PlanFeatureResponse;
import com.scigraphrag.core.modules.billing.dto.response.PlanResponse;
import com.scigraphrag.core.modules.billing.dto.response.SubscriptionResponse;
import com.scigraphrag.core.modules.billing.enums.ApiPaymentStatus;
import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import com.scigraphrag.core.modules.billing.service.CreditService;
import com.scigraphrag.core.modules.billing.service.PaymentService;
import com.scigraphrag.core.modules.billing.service.PlanService;
import com.scigraphrag.core.modules.billing.service.SubscriptionService;
import java.util.List;
import org.mapstruct.Mapper;

@Mapper(config = CoreMapperConfig.class)
public interface BillingMapper {
    PlanFeatureResponse toResponse(PlanService.PlanFeatureView source);

    PlanResponse toResponse(PlanService.PlanView source);

    List<PlanResponse> toPlanResponses(List<PlanService.PlanView> source);

    PaymentService.CheckoutDraft toDraft(CreateCheckoutRequest source);

    PaymentResponse toResponse(PaymentService.PaymentView source);

    SubscriptionResponse toResponse(SubscriptionService.SubscriptionView source);

    CreditWalletResponse toResponse(CreditService.WalletView source);

    CreditLedgerEntryResponse toResponse(CreditService.LedgerEntryView source);

    CreditPageMetadataResponse toResponse(CreditService.PageView source);

    CreditLedgerPageResponse toResponse(CreditService.LedgerPage source);

    default ApiPaymentStatus toApiStatus(PaymentStatus source) {
        if (source == null) return null;
        return switch (source) {
            case PENDING -> ApiPaymentStatus.PENDING;
            case SUCCEEDED -> ApiPaymentStatus.PAID;
            case FAILED, RECONCILIATION_REQUIRED -> ApiPaymentStatus.FAILED;
            case CANCELLED -> ApiPaymentStatus.CANCELLED;
            case EXPIRED -> ApiPaymentStatus.EXPIRED;
        };
    }
}
