/**
 * Módulo de pagamentos.
 *
 * <p>Responsável pelo ciclo de vida do pagamento: criação, autorização, captura,
 * liquidação, cancelamento e máquina de estados. É a porta de entrada REST da
 * API e orquestra a comunicação com o PSP.</p>
 *
 * <p>Pode depender de {@code com.paysim.shared} e de serviços públicos de
 * {@code merchants}. Não deve acessar repositórios de outros módulos
 * diretamente.</p>
 */
package com.paysim.payments;
