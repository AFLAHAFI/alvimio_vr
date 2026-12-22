# Moves the emulated phone slowly through its virtual room, to test that windows stay where they are.
import time, grpc
import emulator_controller_pb2 as pb, emulator_controller_pb2_grpc as rpc
s = rpc.EmulatorControllerStub(grpc.insecure_channel("localhost:8554"))
M = pb.PhysicalModelValue
def get(t): return list(s.getPhysicalModel(M(target=t)).value.data)
def put(t, v): s.setPhysicalModel(M(target=t, value=pb.ParameterValue(data=v)))
p = get(M.POSITION); r = get(M.ROTATION); print("start", p, r, flush=True)
def go(dx, dy, dz, sec):
    global p
    n = int(sec * 20); a = list(p)
    for i in range(1, n + 1):
        k = i / n; k = k * k * (3 - 2 * k)
        put(M.POSITION, [a[0] + dx * k, a[1] + dy * k, a[2] + dz * k]); time.sleep(0.05)
    p = [a[0] + dx, a[1] + dy, a[2] + dz]; print("%.1f" % time.time(), "now", [round(v, 2) for v in p], flush=True)
go(0.15, 0, 0, 2); go(-0.3, 0, 0, 3); go(0.15, 0, 0, 2)   # side to side: lets ARCore learn the room
go(0.4, 0, 0, 4); time.sleep(2)                            # step right
go(-0.4, 0, -0.5, 5); time.sleep(3)                        # step forward
