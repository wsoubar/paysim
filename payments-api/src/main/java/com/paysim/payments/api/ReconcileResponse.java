package com.paysim.payments.api;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
        Resultado da conciliação administrativa. `reconciled` indica se uma
        transição de estado foi aplicada nesta chamada; `psp_status` é o estado
        devolvido pelo PSP, quando consultado com sucesso.
        """)
public record ReconcileResponse(
        PaymentResponse payment,
        boolean reconciled,
        String pspStatus,
        String reason) {
}
