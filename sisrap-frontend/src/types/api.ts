
/** LocalDateTime de Java: "AAAA-MM-DDTHH:MM[:SS[.fff]]", sin zona. */
export type FechaHoraLocal = string;
/** LocalDate de Java: "AAAA-MM-DD". */
export type FechaLocal = string;
/** LocalTime de Java: "HH:MM[:SS]". */
export type HoraLocal = string;
/** Instant de Java: ISO con "Z". */
export type Instante = string;

// ---------------------------------------------------------------------------
// simulacion/dominio
// ---------------------------------------------------------------------------

/** EscenarioSimulacion */
export type EscenarioSimulacion =
  | 'OPERACION_DIARIA'
  | 'SIMULACION_CINCO_DIAS'
  | 'COLAPSO_LOGISTICO';

/** EstadoSimulacion */
export type EstadoSimulacion =
  | 'DETENIDA'
  | 'EJECUTANDO'
  | 'PAUSADA'
  | 'FINALIZADA'
  | 'ERROR';

/** PuntoSimulacion */
export interface PuntoSimulacion {
  x: number;
  y: number;
}

/**
 * VehiculoSnapshot. `estado` es texto libre en el backend; los valores
 * que escribe hoy son los de EstadoVehiculo.
 */
export interface VehiculoSnapshot {
  idVehiculo: string;
  estado: string;
  x: number;
  y: number;
  /** Solo mientras la unidad está averiada. */
  averia?: AveriaUnidad | null;
  /** Lo reemplazó averia.tipo. Solo lo menciona useMapCanvas, que no está en uso. */
  tipoAveria?: undefined;
  pedidoObjetivo: number | null;
  caminoActual: PuntoSimulacion[];
  capacidadPaquetes: number;
  cargaActualPaquetes: number;
  cargaPorRecogerPaquetes: number;
  entregasPendientes: number;
  /** Avance visual sobre una calle; no reemplaza el nodo operativo x/y. */
  xVisual?: number;
  yVisual?: number;
  secuenciaMovimiento?: number;
  movimientosRecientes?: Array<{ secuencia: number; x: number; y: number }>;
  /** Salida del último almacén; null si la unidad no tiene plan o aún no sale. */
  horaSalida?: FechaHoraLocal | null;
  /** Llegada a su destino inmediato, cliente o almacén. */
  horaLlegadaEstimada?: FechaHoraLocal | null;
  /** Kilómetros desde la salida. */
  distanciaRecorridaKm?: number | null;
  /** Kilómetros hasta el destino inmediato. */
  distanciaPorRecorrerKm?: number | null;
  /** La unidad está detenida en su hora de alimentación. */
  enRefrigerio?: boolean;
  /** Franja de refrigerio de la unidad en el turno actual. */
  refrigerioInicio?: FechaHoraLocal | null;
  refrigerioFin?: FechaHoraLocal | null;
}

/** AveriaSnapshot: momentos según las reglas del escenario. */
export interface AveriaUnidad {
  tipo: TipoAveria;
  fechaOcurrencia: FechaHoraLocal;
  /** Hasta cuándo se queda en el lugar; después sigue su ruta (tipo 1) o va al taller. */
  finInmovilizacion: FechaHoraLocal;
  horaRetornoEstimada: FechaHoraLocal;
  enTaller: boolean;
  /** Lugar de la avería, aunque la unidad ya esté en el taller. */
  x: number;
  y: number;
}

/** Tramo confirmado por el motor para reproducción local en Canvas. */
export interface MovimientoVehiculo {
  idVehiculo: string;
  secuencia: number;
  origen: PuntoSimulacion;
  destino: PuntoSimulacion;
  inicioSimulado: FechaHoraLocal;
  finSimulado: FechaHoraLocal;
}

/** Lote acotado de tramos emitidos durante un ciclo del motor. */
export interface LoteMovimientosVehiculo {
  idSimulacion: number;
  movimientos: MovimientoVehiculo[];
}

/** Tramo programado por Java. El navegador completa el movimiento a 60 FPS. */
export interface TramoProgramadoVehiculo {
  secuencia: number;
  origen: PuntoSimulacion;
  destino: PuntoSimulacion;
  inicioSimulado: FechaHoraLocal;
  finSimulado: FechaHoraLocal;
  velocidadKmh: number;
  distanciaKm: number;
}

/** Revisión completa de la ruta vigente para un vehículo. */
export interface RutaProgramadaVehiculo {
  idVehiculo: string;
  revisionRuta: number;
  posicionActual: PuntoSimulacion;
  activa: boolean;
  tramos: TramoProgramadoVehiculo[];
}

/** Instrucciones enviadas únicamente cuando se crea, cancela o cambia una ruta. */
export interface LoteRutasProgramadas {
  idSimulacion: number;
  relojSimulado: FechaHoraLocal;
  instanteServidorEpochMs: number;
  /** Relación inicial entre nanosegundos simulados y reales; se corrige con muestras posteriores. */
  factorTemporal: number;
  rutas: RutaProgramadaVehiculo[];
}

/** Evento leído desde el registro compartido de una corrida. */
export interface EventoSimulacion {
  idEvento: number;
  tipo: 'MOVIMIENTOS' | 'ESTADO';
  relojSimulado: FechaHoraLocal;
  contenido: LoteMovimientosVehiculo | SnapshotSimulacion;
}

export interface PaginaEventosSimulacion {
  eventos: EventoSimulacion[];
  siguienteCursor: number;
  hayMas: boolean;
}

/** Notificación SSE pequeña; el contenido completo se recupera por cursor. */
export interface NotificacionSimulacion {
  snapshot: SnapshotSimulacion;
  ultimoIdEvento: number;
  instanteServidorEpochMs: number;
}

/** VentanaEnvios: filtro por tiempo, medido con el reloj simulado. */
export type VentanaEnvios = 'TODOS' | 'ENTREGADOS' | 'POR_ENTREGAR';

/** EnvioSimulacion.EstadoAsignacion */
export type EstadoAsignacion =
  | 'SIN_ASIGNAR'
  | 'PROGRAMADA'
  | 'EN_RUTA'
  | 'EN_ATENCION'
  | 'ENTREGADA'
  | 'REASIGNADA'
  | 'TRASVASADA';

/**
 * EnvioSimulacion.Asignacion. La ruta solo trae esquinas y tiene tres partes:
 * lo recorrido, el tramo en curso y las paradas estimadas por distancia Manhattan.
 */
export interface AsignacionEnvio {
  idVehiculo: string | null;
  estado: EstadoAsignacion;
  cantidad: number;
  productos: string[];
  rutaRecorrida: PuntoSimulacion[];
  rutaPendiente: PuntoSimulacion[];
  rutaEstimada: PuntoSimulacion[];
  horaSalida: FechaHoraLocal | null;
  horaLlegada: FechaHoraLocal | null;
  /** true si horaLlegada ya ocurrió; false si es una estimación. */
  llegadaReal: boolean;
  horaEntrega: FechaHoraLocal | null;
}

/** EnvioSimulacion */
export interface EnvioSimulacion {
  idPedido: number;
  idCliente: string;
  destino: PuntoSimulacion;
  horasLimite: number;
  fechaRegistro: FechaHoraLocal;
  fechaLimite: FechaHoraLocal;
  estado: EstadoPedido;
  cantidad: number;
  cantidadEntregada: number;
  entregaParcial: boolean;
  asignaciones: AsignacionEnvio[];
}

/** ProductoEnvio: un paquete de un pedido y la unidad que lo lleva o lo entregó. */
export interface ProductoEnvio {
  idProducto: string;
  idPedido: number;
  idCliente: string;
  idVehiculo: string | null;
  estado: EstadoAsignacion;
  destino: PuntoSimulacion;
  horaLlegada: FechaHoraLocal | null;
  /** true si horaLlegada ya ocurrió; false si es una estimación. */
  llegadaReal: boolean;
  horaEntrega: FechaHoraLocal | null;
  fechaLimite: FechaHoraLocal;
}

/** Qué es cada fila de la consulta de envíos. */
export type VistaListado = 'PEDIDOS' | 'PRODUCTOS';

/** PaginaEnvios: los totales cubren todas las páginas. Según la vista trae envíos o productos. */
export interface PaginaEnvios {
  idSimulacion: number | null;
  relojSimulado: FechaHoraLocal | null;
  vista: VistaListado;
  ventana: VentanaEnvios;
  horas: number;
  totalPedidos: number;
  totalProductos: number;
  pagina: number;
  tamanio: number;
  envios: EnvioSimulacion[];
  productos: ProductoEnvio[];
}

/** ResumenPedidosSimulacion */
export interface ResumenPedidosSimulacion {
  total: number;
  futuros: number;
  pendientes: number;
  enRuta: number;
  reasignados: number;
  retrasados: number;
  entregados: number;
  retrasadosSinEntregar: number;
  retrasadosEntregados: number;
  retrasadosEnRuta: number;
}

/**
 * SnapshotSimulacion. Cuando no hay corrida (DETENIDA inicial) escenario,
 * relojSimulado, fechaHoraInicio, fechaHoraFin, idSimulacion y mensaje
 * llegan en null.
 */
export interface SnapshotSimulacion {
  idSimulacion: number | null;
  estado: EstadoSimulacion;
  escenario: EscenarioSimulacion | null;
  relojSimulado: FechaHoraLocal | null;
  fechaHoraInicio: FechaHoraLocal | null;
  fechaHoraFin: FechaHoraLocal | null;
  algoritmo: string | null;
  perfil: string | null;
  pedidos: ResumenPedidosSimulacion;
  bloqueosActivos: number;
  vehiculos: VehiculoSnapshot[];
  mensaje: string | null;
  indicadores?: IndicadoresOperacion | null;
  /** Cambia ante operaciones forzadas para refrescar averías y bloqueos sin polling. */
  revisionOperativa: number;
  /** Unidades en su hora de alimentación. Es escalonado: nunca descansa toda la flota. */
  unidadesEnRefrigerio?: number;
  /** Hora real de inicio y de fin de la corrida, según el servidor. */
  inicioReal?: Instante | null;
  finReal?: Instante | null;
  jornada?: JornadaActual | null;
}

/** JornadaActual: turno vigente con los horarios configurados. */
export interface JornadaActual {
  turno: number;
  inicio: FechaHoraLocal;
  fin: FechaHoraLocal;
  /** Ventana en que las unidades se turnan para su refrigerio. */
  refrigerioInicio: FechaHoraLocal;
  refrigerioFin: FechaHoraLocal;
}

/** UsoTipo: trabajo realizado por las unidades de un tipo durante la corrida. */
export interface UsoTipo {
  tipo: TipoFlota;
  cantidadTotal: number;
  /** Unidades que se movieron al menos una vez. */
  unidadesUsadas: number;
  distanciaKm: number;
  costoSoles: number;
}

export interface IndicadoresOperacion {
  distanciaRecorridaKm: number;
  costoTransporteAcumuladoSoles: number;
  utilizacionPorTipo: Array<{
    tipo: string;
    cantidadTotal: number;
    activos: number;
    porcentajeOcupacionActual: number;
    porcentajeUtilizacionAcumulada: number;
  }>;
  usoPorTipo?: UsoTipo[];
  evolucion: Array<{
    instante: FechaHoraLocal;
    distanciaRecorridaKm: number;
    costoTransporteAcumuladoSoles: number;
    entregados: number;
    retrasados: number;
    porcentajeLlegadasEnPlazo: number;
  }>;
}

/** SimulacionController.IniciarSimulacionRequest */
export interface IniciarSimulacionRequest {
  escenario: EscenarioSimulacion;
  fechaInicio: FechaLocal;
  horaInicio?: string;
  semilla: number | null;
}

// ---------------------------------------------------------------------------
// sesion/api
// ---------------------------------------------------------------------------

/** SesionController.SesionCreadaRespuesta */
export interface SesionCreadaRespuesta {
  sesionId: string;
  token: string;
  creadaEn: Instante;
  expiraEn: Instante;
}

/** SesionController.SesionRespuesta */
export interface SesionRespuesta {
  sesionId: string;
  creadaEn: Instante;
  ultimaActividadEn: Instante;
  expiraEn: Instante;
}

// ---------------------------------------------------------------------------
// mapa
// ---------------------------------------------------------------------------

/** MapaCiudad */
export interface MapaCiudad {
  idCiudad: number;
  nombre: string;
  anchoKm: number;
  altoKm: number;
}

// ---------------------------------------------------------------------------
// almacen
// ---------------------------------------------------------------------------

/** TipoAlmacen */
export type TipoAlmacen = 'CENTRAL' | 'INTERMEDIO';

/** AlmacenOperativo. capacidadMaxima/stockActual en null = ilimitado (central). */
export interface AlmacenOperativo {
  idAlmacen: string;
  nombre: string;
  tipo: TipoAlmacen;
  ubicacionX: number;
  ubicacionY: number;
  capacidadMaxima: number | null;
  stockActual: number | null;
  horaRecarga: HoraLocal | null;
}

// ---------------------------------------------------------------------------
// flota
// ---------------------------------------------------------------------------

/** EstadoVehiculo */
export type EstadoVehiculo =
  | 'DISPONIBLE'
  | 'EN_RUTA'
  | 'EN_AVERIA'
  | 'EN_MANTENIMIENTO'
  | 'RETORNANDO_ALMACEN';

/** VehiculoOperativo. `tipo` es el texto de la columna vehiculo.tipo. */
export interface VehiculoOperativo {
  idVehiculo: string;
  tipo: string;
  capacidadPaquetes: number;
  velocidadKmh: number;
  costoPorKm: number;
  estado: EstadoVehiculo;
  posicionX: number;
  posicionY: number;
  idConductorActual: string | null;
}

/** TipoAveria: los únicos tres tipos del caso. */
export type TipoAveria = 'TIPO1_MENOR' | 'TIPO2_INTERMEDIA' | 'TIPO3_MAYOR';

/** AveriaVehiculo */
export interface AveriaVehiculo {
  idIncidencia: number;
  idVehiculo: string;
  tipoAveria: TipoAveria;
  ubicacionX: number;
  ubicacionY: number;
  fechaOcurrencia: FechaHoraLocal;
  horaRetornoEstimada: FechaHoraLocal | null;
  activa: boolean;
}

/** TipoMantenimiento */
export type TipoMantenimiento = 'PREVENTIVO' | 'CORRECTIVO';

/** MantenimientoVehiculo */
export interface MantenimientoVehiculo {
  idMantenimiento: number;
  idVehiculo: string;
  tipo: TipoMantenimiento;
  fechaInicio: FechaHoraLocal;
  fechaFin: FechaHoraLocal;
  activo: boolean;
}

// ---------------------------------------------------------------------------
// pedido
// ---------------------------------------------------------------------------

/** EstadoPedido */
export type EstadoPedido =
  | 'PENDIENTE'
  | 'EN_RUTA'
  | 'ENTREGADO'
  | 'REASIGNADO'
  | 'RETRASADO';

/** TipoPrioridad */
export type TipoPrioridad =
  | 'REGULAR_36H'
  | 'PRIORIZADO_18H'
  | 'PRIORIZADO_12H'
  | 'PRIORIZADO_8H'
  | 'PRIORIZADO_4H';

/** PedidoOperativo */
export interface PedidoOperativo {
  idPedido: number;
  idCliente: string;
  cantidadQq: number;
  prioridad: TipoPrioridad;
  horasLimite: number;
  fechaLlegada: FechaHoraLocal;
  fechaEntregaReal: FechaHoraLocal | null;
  estado: EstadoPedido;
  ubicacionX: number;
  ubicacionY: number;
}

/** PaginaPedidos */
export interface PaginaPedidos {
  contenido: PedidoOperativo[];
  total: number;
  pagina: number;
  tamanio: number;
}

// ---------------------------------------------------------------------------
// bloqueo
// ---------------------------------------------------------------------------

/** EstadoBloqueo */
export type EstadoBloqueo = 'PROGRAMADO' | 'ACTIVO' | 'FINALIZADO' | 'CANCELADO';

/** BloqueoController.PuntoRespuesta */
export interface PuntoRespuesta {
  x: number;
  y: number;
}


/** BloqueoController.CrearBloqueoRequest */
export interface CrearBloqueoRequest {
  inicio: FechaHoraLocal;
  fin: FechaHoraLocal;
  vertices: PuntoRespuesta[];
}

/** BloqueoController.BloqueoRespuesta */
export interface BloqueoRespuesta {
  idIncidencia: number;
  inicio: FechaHoraLocal;
  fin: FechaHoraLocal;
  estado: EstadoBloqueo;
  vertices: PuntoRespuesta[];
}

// ---------------------------------------------------------------------------
// Errores (ResponseStatusException de Spring Boot)
// ---------------------------------------------------------------------------

/** Cuerpo por defecto de un error de Spring Boot. */
export interface ErrorSpring {
  timestamp?: string;
  status?: number;
  error?: string;
  message?: string;
  path?: string;
}

/** Plantillas configurables ANTES de iniciar; las unidades reales se recrean al comenzar. */
export interface AlmacenConfigurado {
  idAlmacen: string;
  nombre: string;
  tipo: TipoAlmacen;
  ubicacionX: number;
  ubicacionY: number;
  capacidadMaxima: number | null;
}

export type TipoFlota = 'AUTO' | 'MOTO' | 'BICICLETA';
export interface TipoFlotaConfigurado {
  tipo: TipoFlota;
  cantidad: number;
  capacidadPaquetes: number;
  velocidadKmh: number;
  costoPorKm: number;
}
export interface ConfiguracionOperativa {
  almacenes: AlmacenConfigurado[];
  flota: TipoFlotaConfigurado[];
}

/** Resultado persistido de una simulación. */
export interface ResultadoPersistido {
  idSimulacion: number;
  escenario: string;
  estado: string;
  fechaInicio: FechaHoraLocal | null;
  fechaFin: FechaHoraLocal | null;
  tiempoRealMs: number;
  totalPedidos: number;
  entregados: number;
  retrasados: number;
  costoPlanificado: number;
  distanciaPlanificadaKm: number;
  idPedidoColapso?: number | null;
  instanteColapso?: FechaHoraLocal | null;
  usoPorTipo?: UsoTipo[];
  diagnosticos?: Array<{ instante: FechaHoraLocal; idPedido: number; motivo: string }>;
  pedidos: Array<{
    idPedido: number; cliente: string; cantidad: number; prioridad: string;
    fechaRegistro: FechaHoraLocal; fechaArribo: FechaHoraLocal | null;
    fechaEntrega: FechaHoraLocal | null; estado: string; x: number; y: number;
  }>;
  incidencias: Array<{
    idIncidencia: number; tipo: string; fechaOcurrencia: FechaHoraLocal;
    activa: boolean; inicioBloqueo: FechaHoraLocal | null; finBloqueo: FechaHoraLocal | null;
    idVehiculo: string | null; tipoAveria: string | null;
    x: number | null; y: number | null;
    retornoEstimado: FechaHoraLocal | null;
    vertices: Array<{ orden: number; x: number; y: number }>;
  }>;
  mantenimientos: Array<{
    idMantenimiento: number; idVehiculo: string; tipo: string;
    inicio: FechaHoraLocal; fin: FechaHoraLocal; activo: boolean;
  }>;
  flotaInicial: Array<{
    idVehiculo: string; tipo: string; capacidadPaquetes: number;
    velocidadKmh: number; costoPorKm: number;
  }>;
  almacenesIniciales: Array<{
    idAlmacen: string; nombre: string; tipo: string;
    x: number; y: number; capacidadMaxima: number | null;
  }>;
}

export interface CargaHistorica {
  huella: string;
  anio: number;
  mes: number;
  filas: number;
  fechaCarga: string;
}

/** Posiciones realmente ejecutadas por vehículo y persistidas por corrida. */
export interface ResumenRecorridoVehiculo {
  idVehiculo: string;
  tipo: string;
  puntos: number;
  distanciaRecorridaKm: number;
  primerRegistro: FechaHoraLocal | null;
  ultimoRegistro: FechaHoraLocal | null;
}

export interface PuntoRecorridoVehiculo {
  instante: FechaHoraLocal;
  x: number;
  y: number;
  estado: string;
  fase: string;
  evento: string;
  cargaPaquetes: number;
  pedidoObjetivo: number | null;
  distanciaTramoKm: number;
}

export interface DetalleRecorridoVehiculo {
  idSimulacion: number;
  idVehiculo: string;
  tipo: string;
  distanciaRecorridaKm: number;
  puntos: PuntoRecorridoVehiculo[];
}

/**
 * SemaforoFiltro: Define los estados visuales para la ocupación de
 * Unidades de Transporte (D06) y la capacidad de Almacenes (D07).
 */
export type SemaforoFiltro = 'VERDE' | 'AMARILLO' | 'ROJO' | 'VACIO';

/**
 * FiltrosOperacion: Estructura global para mantener el estado de
 * los filtros seleccionados en los paneles laterales.
 */
export interface FiltrosOperacion {
  tiposVehiculo: TipoFlota[];
  semaforoVehiculos: SemaforoFiltro[];
  semaforoAlmacenes: SemaforoFiltro[];
}
