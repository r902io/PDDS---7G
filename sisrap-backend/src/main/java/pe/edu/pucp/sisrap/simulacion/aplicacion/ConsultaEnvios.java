package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.Asignacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.EstadoAsignacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PaginaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.ProductoEnvio;
import pe.edu.pucp.sisrap.simulacion.dominio.VentanaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.VistaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.VistaListado;

/** Filtra y pagina una vista de envíos: los filtros de tiempo usan el reloj simulado. */
final class ConsultaEnvios {

    static final int TAMANIO_MAXIMO = 2_000;
    static final int HORAS_MAXIMAS = 720;
    private static final int HORAS_POR_DEFECTO = 4;

    private ConsultaEnvios() { }

    static PaginaEnvios consultar(VistaEnvios vista, VistaListado listado, VentanaEnvios ventana, int horas,
                                  String busqueda, int pagina, int tamanio) {
        if (listado == null) throw new IllegalArgumentException("La vista es obligatoria");
        if (ventana == null) throw new IllegalArgumentException("La ventana es obligatoria");
        if (pagina < 0) throw new IllegalArgumentException("La página no puede ser negativa");
        if (tamanio <= 0 || tamanio > TAMANIO_MAXIMO) {
            throw new IllegalArgumentException("El tamaño debe estar entre 1 y " + TAMANIO_MAXIMO);
        }
        if (horas <= 0 || horas > HORAS_MAXIMAS) {
            throw new IllegalArgumentException("Las horas deben estar entre 1 y " + HORAS_MAXIMAS);
        }

        List<EnvioSimulacion> filtrados = filtrarPorVentana(vista, ventana, horas);
        String texto = busqueda == null ? "" : busqueda.trim().toLowerCase(Locale.ROOT);
        if (listado == VistaListado.PRODUCTOS) {
            return paginarProductos(vista, filtrados, ventana, horas, texto, pagina, tamanio);
        }
        if (!texto.isEmpty()) {
            filtrados = filtrados.stream().filter(e -> coincide(e, texto)).toList();
        }

        int totalProductos = 0;
        for (EnvioSimulacion envio : filtrados) totalProductos += productos(envio, ventana);

        return new PaginaEnvios(vista.idSimulacion(), vista.relojSimulado(), listado, ventana, horas,
                filtrados.size(), totalProductos, pagina, tamanio,
                recortar(filtrados, pagina, tamanio), List.of());
    }

    private static <T> List<T> recortar(List<T> filas, int pagina, int tamanio) {
        long inicio = Math.min((long) pagina * tamanio, filas.size());
        long fin = Math.min(inicio + tamanio, filas.size());
        return filas.subList((int) inicio, (int) fin);
    }

    /**
     * Una fila por paquete. Lo entregado va de lo más reciente a lo más antiguo y lo
     * pendiente por hora de llegada, aunque un pedido viaje repartido en varias unidades.
     */
    private static PaginaEnvios paginarProductos(VistaEnvios vista, List<EnvioSimulacion> envios,
                                                 VentanaEnvios ventana, int horas, String texto,
                                                 int pagina, int tamanio) {
        List<ProductoEnvio> productos = new ArrayList<>();
        Set<Long> pedidos = new HashSet<>();
        for (EnvioSimulacion envio : envios) {
            boolean todoElPedido = texto.isEmpty() || coincideElPedido(envio, texto);
            for (Asignacion a : envio.asignaciones()) {
                // El paquete figura una sola vez, en la unidad que lo tiene ahora.
                if (a.estado() == EstadoAsignacion.REASIGNADA || a.estado() == EstadoAsignacion.TRASVASADA) continue;
                boolean todaLaLinea = todoElPedido || coincideLaUnidad(a, texto);
                for (String producto : a.productos()) {
                    if (!todaLaLinea && !producto.contains(texto)) continue;
                    pedidos.add(envio.idPedido());
                    productos.add(new ProductoEnvio(producto, envio.idPedido(), envio.idCliente(), a.idVehiculo(),
                            a.estado(), envio.destino(), a.horaLlegada(), a.llegadaReal(), a.horaEntrega(),
                            envio.fechaLimite()));
                }
            }
        }
        // El orden es estable: los paquetes de una misma parada siguen juntos y numerados.
        if (ventana == VentanaEnvios.ENTREGADOS) {
            productos.sort(Comparator.comparing(ProductoEnvio::horaEntrega).reversed());
        } else if (ventana == VentanaEnvios.POR_ENTREGAR) {
            productos.sort(Comparator.comparing(p -> p.horaLlegada() != null ? p.horaLlegada() : p.fechaLimite()));
        }
        return new PaginaEnvios(vista.idSimulacion(), vista.relojSimulado(), VistaListado.PRODUCTOS, ventana, horas,
                pedidos.size(), productos.size(), pagina, tamanio, List.of(), recortar(productos, pagina, tamanio));
    }

    /** Un envío completo, con todas sus unidades, aunque no esté en la página actual. */
    static PaginaEnvios consultarPedido(VistaEnvios vista, long idPedido) {
        List<EnvioSimulacion> envio = vista.envios().stream()
                .filter(e -> e.idPedido() == idPedido).toList();
        int productos = envio.stream().mapToInt(EnvioSimulacion::cantidad).sum();
        return new PaginaEnvios(vista.idSimulacion(), vista.relojSimulado(), VistaListado.PEDIDOS,
                VentanaEnvios.TODOS, HORAS_POR_DEFECTO, envio.size(), productos, 0, 1, envio, List.of());
    }

    private static List<EnvioSimulacion> filtrarPorVentana(VistaEnvios vista, VentanaEnvios ventana, int horas) {
        LocalDateTime reloj = vista.relojSimulado();
        if (ventana == VentanaEnvios.TODOS) return vista.envios();
        if (reloj == null) return List.of();
        List<EnvioSimulacion> filtrados = new ArrayList<>();
        for (EnvioSimulacion envio : vista.envios()) {
            List<Asignacion> lineas = ventana == VentanaEnvios.ENTREGADOS
                    ? entregadasDesde(envio, reloj.minusHours(horas), reloj)
                    : porEntregarHasta(envio, reloj.plusHours(horas));
            if (lineas.isEmpty()) continue;
            filtrados.add(new EnvioSimulacion(envio.idPedido(), envio.idCliente(), envio.destino(),
                    envio.horasLimite(), envio.fechaRegistro(), envio.fechaLimite(), envio.estado(),
                    envio.cantidad(), envio.cantidadEntregada(), envio.entregaParcial(), lineas));
        }
        filtrados.sort(ventana == VentanaEnvios.ENTREGADOS
                ? Comparator.comparing(ConsultaEnvios::ultimaEntrega).reversed()
                        .thenComparingLong(EnvioSimulacion::idPedido)
                : Comparator.comparing(ConsultaEnvios::primeraLlegada)
                        .thenComparingLong(EnvioSimulacion::idPedido));
        return filtrados;
    }

    private static List<Asignacion> entregadasDesde(EnvioSimulacion envio, LocalDateTime desde, LocalDateTime hasta) {
        return envio.asignaciones().stream()
                .filter(a -> a.estado() == EstadoAsignacion.ENTREGADA && a.horaEntrega() != null)
                .filter(a -> !a.horaEntrega().isBefore(desde) && !a.horaEntrega().isAfter(hasta))
                .toList();
    }

    private static List<Asignacion> porEntregarHasta(EnvioSimulacion envio, LocalDateTime hasta) {
        return envio.asignaciones().stream()
                .filter(a -> {
                    if (a.estado() == EstadoAsignacion.SIN_ASIGNAR) {
                        return !envio.fechaLimite().isAfter(hasta);
                    }
                    boolean pendiente = a.estado() == EstadoAsignacion.PROGRAMADA
                            || a.estado() == EstadoAsignacion.EN_RUTA
                            || a.estado() == EstadoAsignacion.EN_ATENCION;
                    return pendiente && a.horaLlegada() != null && !a.horaLlegada().isAfter(hasta);
                })
                .toList();
    }

    private static LocalDateTime ultimaEntrega(EnvioSimulacion envio) {
        return envio.asignaciones().stream().map(Asignacion::horaEntrega)
                .max(Comparator.naturalOrder()).orElseThrow();
    }

    private static LocalDateTime primeraLlegada(EnvioSimulacion envio) {
        return envio.asignaciones().stream()
                .map(a -> a.horaLlegada() != null ? a.horaLlegada() : envio.fechaLimite())
                .min(Comparator.naturalOrder()).orElseThrow();
    }

    /** En una ventana solo cuentan los productos de sus líneas, no todo el pedido. */
    private static int productos(EnvioSimulacion envio, VentanaEnvios ventana) {
        if (ventana == VentanaEnvios.TODOS) return envio.cantidad();
        return envio.asignaciones().stream().mapToInt(Asignacion::cantidad).sum();
    }

    private static boolean coincide(EnvioSimulacion envio, String texto) {
        return coincideElPedido(envio, texto)
                || envio.asignaciones().stream().anyMatch(a -> coincideLaUnidad(a, texto));
    }

    private static boolean coincideElPedido(EnvioSimulacion envio, String texto) {
        return Long.toString(envio.idPedido()).contains(texto)
                || envio.idCliente() != null && envio.idCliente().toLowerCase(Locale.ROOT).contains(texto);
    }

    private static boolean coincideLaUnidad(Asignacion a, String texto) {
        return a.idVehiculo() != null && a.idVehiculo().toLowerCase(Locale.ROOT).contains(texto);
    }
}
