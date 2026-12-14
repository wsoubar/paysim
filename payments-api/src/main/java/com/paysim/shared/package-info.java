/**
 * Módulo compartilhado (shared kernel).
 *
 * <p>Contém apenas tipos estáveis e sem regra de negócio de um módulo
 * específico: dinheiro em centavos, identificadores, relógio, erros de
 * aplicação e envelope de eventos. Não depende de nenhum outro módulo.</p>
 *
 * <p>Mudanças aqui impactam todos os módulos e exigem cuidado extra; regras de
 * negócio devem ficar no módulo dono do conceito.</p>
 */
package com.paysim.shared;
