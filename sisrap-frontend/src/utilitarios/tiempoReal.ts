import type { SnapshotSimulacion } from '../types/api';
import { corridaActiva } from './escenarios';

/**
 * Respaldo local del inicio y el fin reales de una corrida. Solo se usa si el
 * servidor no los informa (inicioReal y finReal del snapshot).
 */
export interface RegistroReal {
  inicio: number;
  fin: number | null;
}

const memoria = new Map<number, RegistroReal>();
const clave = (id: number) => `sisrap.tiempo-real.${id}`;

export function leerRegistroReal(id: number): RegistroReal | null {
  try {
    const texto = localStorage.getItem(clave(id));
    const dato = texto ? (JSON.parse(texto) as RegistroReal) : null;
    if (dato && Number.isFinite(dato.inicio) && (dato.fin === null || Number.isFinite(dato.fin))) return dato;
  } catch {
    // Sin almacenamiento se conserva en memoria.
  }
  return memoria.get(id) ?? null;
}

function guardar(id: number, dato: RegistroReal) {
  memoria.set(id, dato);
  try {
    localStorage.setItem(clave(id), JSON.stringify(dato));
  } catch {
    // Sin almacenamiento se conserva en memoria.
  }
}

export function registrarInicioReal(id: number, inicio: number) {
  guardar(id, { inicio, fin: null });
}

export function registrarFinReal(snapshot: SnapshotSimulacion) {
  if (snapshot.idSimulacion == null || corridaActiva(snapshot)) return;
  const dato = leerRegistroReal(snapshot.idSimulacion);
  if (dato && dato.fin === null) guardar(snapshot.idSimulacion, { ...dato, fin: Date.now() });
}
