"""Libera altura/largura da entrada do YOLOX, para analisar a tela sem tarjas."""
import sys

import onnx

model = onnx.load(sys.argv[1])
graph = model.graph
dims = graph.input[0].type.tensor_type.shape.dim
dims[2].dim_param = "h"
dims[3].dim_param = "w"
graph.output[0].type.tensor_type.shape.dim[1].dim_param = "anchors"
del graph.value_info[:]
onnx.save(model, sys.argv[2])
