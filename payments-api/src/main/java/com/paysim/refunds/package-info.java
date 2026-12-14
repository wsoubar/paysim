/**
 * Módulo de estornos (refunds).
 *
 * <p>Orquestra estornos totais e parciais, validando limites e acionando o PSP
 * quando necessário. A escrituração contábil correspondente pertence ao módulo
 * {@code ledger}.</p>
 *
 * <p>Pode depender de serviços públicos de {@code payments} e
 * {@code com.paysim.shared}. Não deve acessar repositórios de outros módulos
 * diretamente.</p>
 */
package com.paysim.refunds;
