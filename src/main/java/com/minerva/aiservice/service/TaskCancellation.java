package com.minerva.aiservice.service;

import java.util.concurrent.CancellationException;

/**
 * Cancelar una tarea interrumpe su hilo. Las llamadas HTTP interrumpidas llegan
 * como errores de E/S; esto las distingue de una caída real del proveedor.
 */
final class TaskCancellation {
    private TaskCancellation() {
    }

    static void throwIfCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Tarea cancelada.");
        }
    }
}
