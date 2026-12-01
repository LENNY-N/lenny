FROM python:3.10-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 MKL_NUM_THREADS=1
WORKDIR /app
COPY --chmod=0444 requirements.txt .
RUN pip install --no-cache-dir --only-binary=:all: -r requirements.txt
COPY --chmod=0444 category_model.py request_boundaries.py service.py ./
COPY --chmod=0444 artifacts/category_model.joblib artifacts/
RUN chmod 0755 /app/artifacts
USER 65534:65534
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 CMD ["python", "service.py", "health"]
CMD ["python", "service.py"]
