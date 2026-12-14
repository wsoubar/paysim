/**
 * Módulo de ledger (razão contábil).
 *
 * <p>Registra lançamentos de dupla entrada derivados dos fatos financeiros do
 * sistema. É append-only: correções acontecem por novos lançamentos, nunca por
 * alteração ou remoção dos existentes.</p>
 *
 * <p>Não conhece HTTP nem detalhes de pagamentos; recebe comandos/eventos e
 * mantém os invariantes contábeis. Pode depender apenas de
 * {@code com.paysim.shared}.</p>
 */
package com.paysim.ledger;
