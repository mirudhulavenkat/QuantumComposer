"""Quantum circuit backend for the Android app (FastAPI + Qiskit Aer)."""
from math import pi
from typing import List

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field
from qiskit import QuantumCircuit, qasm2, transpile
from qiskit.circuit.library import (
    HGate, XGate, YGate, ZGate, IGate, SGate, SdgGate, TGate, TdgGate, SXGate,
    SXdgGate, PhaseGate, RXGate, RYGate, RZGate, UGate, CXGate, CCXGate, SwapGate,
)
from qiskit.quantum_info import DensityMatrix, Operator, Pauli, partial_trace
from qiskit_aer import AerSimulator

MAX_QUBITS = 8

# name: (gate class, number of qubits, number of angle parameters)
GATES = {
    "h": (HGate, 1, 0), "x": (XGate, 1, 0), "y": (YGate, 1, 0), "z": (ZGate, 1, 0),
    "i": (IGate, 1, 0), "s": (SGate, 1, 0), "sdg": (SdgGate, 1, 0),
    "t": (TGate, 1, 0), "tdg": (TdgGate, 1, 0), "sx": (SXGate, 1, 0),
    "sxdg": (SXdgGate, 1, 0), "p": (PhaseGate, 1, 1), "rx": (RXGate, 1, 1),
    "ry": (RYGate, 1, 1), "rz": (RZGate, 1, 1), "u": (UGate, 1, 3),
    "cx": (CXGate, 2, 0), "ccx": (CCXGate, 3, 0), "swap": (SwapGate, 2, 0),
}
NON_GATES = {"measure", "reset", "barrier"}


class Op(BaseModel):
    gate: str
    qubits: List[int]                       # for cx/ccx: controls first, target last
    params: List[float] = Field(default_factory=list)  # radians


class Circuit(BaseModel):
    num_qubits: int = Field(ge=1, le=MAX_QUBITS)
    operations: List[Op] = Field(default_factory=list, max_length=200)
    shots: int = Field(default=1024, ge=1, le=100_000)


app = FastAPI(title="Quantum Composer API")


def check(c: Circuit):
    for n, op in enumerate(c.operations):
        name = op.gate.lower()
        where = f"operation {n} ({name})"
        if name not in GATES and name not in NON_GATES:
            raise HTTPException(400, f"{where}: unknown gate")
        if not op.qubits or len(set(op.qubits)) != len(op.qubits):
            raise HTTPException(400, f"{where}: qubits must be non-empty and different")
        if any(q < 0 or q >= c.num_qubits for q in op.qubits):
            raise HTTPException(400, f"{where}: qubit index out of range")
        if name in GATES:
            _, nq, np_ = GATES[name]
            if len(op.qubits) != nq or len(op.params) != np_:
                raise HTTPException(400, f"{where}: needs {nq} qubit(s), {np_} parameter(s)")
        elif name != "barrier" and len(op.qubits) != 1:
            raise HTTPException(400, f"{where}: needs 1 qubit")


def build(c: Circuit) -> QuantumCircuit:
    qc = QuantumCircuit(c.num_qubits, c.num_qubits)
    for op in c.operations:
        name = op.gate.lower()
        if name == "measure":
            qc.measure(op.qubits[0], op.qubits[0])
        elif name == "reset":
            qc.reset(op.qubits[0])
        elif name == "barrier":
            qc.barrier(op.qubits)
        else:
            cls = GATES[name][0]
            qc.append(cls(*op.params), op.qubits)
    return qc


def snapshot(rho: DensityMatrix, n: int) -> dict:
    """Probabilities + one Bloch vector per qubit."""
    bloch = []
    for q in range(n):
        others = [i for i in range(n) if i != q]
        one = partial_trace(rho, others) if others else rho
        x, y, z = (float(one.expectation_value(Pauli(a)).real) for a in "XYZ")
        bloch.append({"qubit": q, "x": round(x, 6), "y": round(y, 6), "z": round(z, 6)})
    probs = {
        format(i, f"0{n}b"): round(float(p), 6)
        for i, p in enumerate(rho.probabilities()) if p > 1e-9
    }
    return {"probabilities": probs, "bloch": bloch}


@app.get("/gates")
def gates():
    """The app can build its gate palette from this."""
    out = [{"name": k, "qubits": v[1], "params": v[2]} for k, v in GATES.items()]
    out += [{"name": k, "qubits": 1, "params": 0} for k in sorted(NON_GATES)]
    return out


@app.post("/run")
def run(c: Circuit):
    """Shot-based simulation on Aer: the histogram and the QASM console."""
    check(c)
    qc = build(c)
    console = qasm2.dumps(qc)
    if not any(o.gate.lower() == "measure" for o in c.operations):
        qc.measure(range(c.num_qubits), range(c.num_qubits))
    sim = AerSimulator()
    counts = sim.run(transpile(qc, sim), shots=c.shots).result().get_counts()
    return {
        "counts": counts,
        "probabilities": {k: v / c.shots for k, v in sorted(counts.items())},
        "qasm": console,
    }


@app.post("/steps")
def steps(c: Circuit):
    """State after every gate, to animate the Bloch sphere."""
    check(c)
    n = c.num_qubits
    rho = DensityMatrix.from_label("0" * n)
    result = [{"step": 0, "gate": "start", "qubits": [], **snapshot(rho, n)}]
    for i, op in enumerate(c.operations, start=1):
        name = op.gate.lower()
        if name == "measure":
            # average over both outcomes (no single random result is chosen)
            z = Operator(ZGate())
            rho = DensityMatrix(0.5 * (rho.data + rho.evolve(z, op.qubits).data), rho.dims())
        elif name == "reset":
            r = QuantumCircuit(1)
            r.reset(0)
            rho = rho.evolve(r.to_instruction(), op.qubits)
        elif name != "barrier":
            rho = rho.evolve(Operator(GATES[name][0](*op.params)), op.qubits)
        result.append({"step": i, "gate": name, "qubits": op.qubits, **snapshot(rho, n)})
    return {"steps": result}
