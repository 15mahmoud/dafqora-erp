FROM python:3.12-slim
WORKDIR /console
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY console.py setup_console.py ./
COPY templates ./templates
COPY static ./static
USER 10001:10001
EXPOSE 8080
CMD ["waitress-serve", "--listen=0.0.0.0:8080", "--max-request-body-size=8192", "--call", "console:create_app"]
