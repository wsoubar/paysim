/**
 * Módulo de webhooks.
 *
 * <p>Gerencia endpoints cadastrados pelos comerciantes e a entrega de
 * notificações assíncronas, incluindo assinatura, tentativas, backoff e
 * idempotência do lado do consumidor.</p>
 *
 * <p>Consome eventos publicados pelos demais módulos; não acessa repositórios
 * de pagamentos diretamente. Pode depender de {@code com.paysim.shared}.</p>
 */
package com.paysim.webhooks;
