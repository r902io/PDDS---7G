package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;

/**
 * Supervisión temporal de pedidos ya comprometidos en una ruta.
 * No modifica la ruta: calcula ETA, holgura y nivel de riesgo para que el
 * MotorSimulacion decida si corresponde reoptimizar en el siguiente nodo seguro.
 */
public final class SupervisorSlaOperativo {
    public static final double HOLGURA_ALERTA_HORAS = 2.0;

    public enum Nivel { SEGURO, ALERTA, TARDIO, SIN_ETA }

    public record PedidoSupervisado(
            long idPedido,
            LocalDateTime fechaLimite,
            LocalDateTime eta,
            double holguraMinutos,
            Nivel nivel) { }

    public record ResultadoRuta(
            String idVehiculo,
            List<PedidoSupervisado> pedidos,
            int tardios,
            double retrasoTotalMinutos,
            double holguraMinimaMinutos,
            boolean requiereIntervencion,
            boolean fisicamenteViable) {
        public ResultadoRuta {
            pedidos = List.copyOf(pedidos);
        }
    }

    private SupervisorSlaOperativo() { }

    public static ResultadoRuta evaluar(Ruta ruta, String idVehiculo) {
        if (ruta == null) throw new IllegalArgumentException("La ruta es obligatoria");
        ruta.recalcular();
        List<PedidoSupervisado> resultados = new ArrayList<>();
        int tardios = 0;
        double retrasoTotal = 0.0;
        double holguraMinima = Double.POSITIVE_INFINITY;

        for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
            Pedido pedido = ruta.getSecuenciaPedidos().get(i);
            double horasRelativas = ruta.horaCumplimientoSlaDe(i);
            if (!Double.isFinite(horasRelativas)) {
                resultados.add(new PedidoSupervisado(pedido.getIdPedido(), pedido.getFechaLimite(),
                        null, Double.NEGATIVE_INFINITY, Nivel.SIN_ETA));
                tardios++;
                holguraMinima = Double.NEGATIVE_INFINITY;
                retrasoTotal += 1_000_000.0;
                continue;
            }
            LocalDateTime eta = ruta.getInicio().plusNanos(
                    Math.round(horasRelativas * 3_600_000_000_000.0));
            double holgura = Duration.between(eta, pedido.getFechaLimite()).toNanos() / 60_000_000_000.0;
            Nivel nivel;
            if (holgura < -1e-7) {
                nivel = Nivel.TARDIO;
                tardios++;
                retrasoTotal += -holgura;
            } else if (holgura <= HOLGURA_ALERTA_HORAS * 60.0) {
                nivel = Nivel.ALERTA;
            } else {
                nivel = Nivel.SEGURO;
            }
            holguraMinima = Math.min(holguraMinima, holgura);
            resultados.add(new PedidoSupervisado(pedido.getIdPedido(), pedido.getFechaLimite(),
                    eta, holgura, nivel));
        }

        resultados.sort(Comparator.comparing(PedidoSupervisado::fechaLimite)
                .thenComparingLong(PedidoSupervisado::idPedido));
        boolean fisica = ValidadorSla.fisicamenteViable(ruta);
        boolean intervenir = !fisica || tardios > 0
                || holguraMinima <= HOLGURA_ALERTA_HORAS * 60.0;
        if (resultados.isEmpty()) holguraMinima = Double.POSITIVE_INFINITY;
        return new ResultadoRuta(idVehiculo, resultados, tardios, retrasoTotal,
                holguraMinima, intervenir, fisica);
    }

    public static Comparator<Pedido> ordenEDD() {
        return Comparator.comparing(Pedido::getFechaLimite)
                .thenComparing(Pedido::getFechaLlegada)
                .thenComparing(Pedido::getIdPedido);
    }
}
