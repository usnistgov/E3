# E3

![GitHub repo size](https://img.shields.io/github/repo-size/usnistgov/E3)
![GitHub contributors](https://img.shields.io/github/contributors/usnistgov/E3)
![GitHub stars](https://img.shields.io/github/stars/usnistgov/E3?style=social)
![GitHub forks](https://img.shields.io/github/forks/usnistgov/E3?style=social)

E3, a project at NIST, is an API that performs complex economic analysis.


### Run with Docker
Ensure that docker and docker-compose are installed on your system.

Run with docker-compose:

    $ docker-compose build
    $ docker-compose up

This will run the django development server at http://localhost:8000/. PostgreSQL 
will be used as the database and RabbitMQ and a worker will be created for API
requests.


Note: If you are _running it for the first time_, you need to create a superuser:

1. Run the following command:
```
docker ps
```
2. From the output list, find your CONTAINER ID for the IMAGE `e3_api`. Then run the following commands:
```
docker exec -it [CONTAINER ID] bash
python manage.py makemigrations
python manage.py migrate
python manage.py createsuperuser
```
3. Enter your email and password when prompted.

4. Go to `localhost:8000/login`, and login with your email and password.


5. Obtain your *unique API key* (Please COPY and store somewhere safe - you will only be shown this once).

6. Finally, navigate to:
```
http://localhost:8000/api/v1/analysis/?key=[YOUR_API_KEY]
```

You can now select 'media type', and paste your inputs in the 'contents' box, to send data to E3.

## Getting Started
Clone the repository from [Github](https://github.com/usnistgov/E3.git).

    $ git clone https://github.com/usnistgov/E3.git
    $ cd e3_django


### Run Locally
Activate the virtualenv for your project.

Install project dependencies:

    $ pip install -r requirements.txt

Then simply apply the migrations:

    $ python manage.py migrate

You can now run the development server:

    $ python manage.py runserver

## Configuration

E3 is configured entirely through environment variables. There is no configuration file — an unset variable falls back to
the default below, and a value that cannot be parsed logs a warning and also falls back to that default rather than
failing startup. Values are read once, when the process starts.

### Features

Disabling a feature removes its output key entirely. A request that asks for that output then receives no value for it.

| Variable | Default | Effect |
|---|---|---|
| `E3_ENABLE_UNCERTAINTY` | `true` | Enables the `uncertainty` pipeline and the `uncertainty` input extension |
| `E3_ENABLE_SENSITIVITY` | `true` | Enables the `sensitivity` pipeline and the `sensitivityObjects` input extension |
| `E3_ENABLE_EDGES` | `true` | Enables the `edges` and `edges-baseline` pipelines |

The core analysis stages (`quantity`, `values`, `residualvalue`, `discounted`, `required`, `optional`,
`baseline-measure`, `measure`) are always enabled and are not configurable.

### Uncertainty analysis

These bound the convergence loop. `E3_UNCERTAINTY_TOLERANCE` is the convergence threshold for the total cost and benefit
stops; the loop runs at least `MIN_ITERATIONS` times and then checks its stops every `STRIDE` iterations, giving up after
`MAX_ITERATIONS`.

| Variable | Default |
|---|---|
| `E3_UNCERTAINTY_MAX_ITERATIONS` | `10000` |
| `E3_UNCERTAINTY_MIN_ITERATIONS` | `500` |
| `E3_UNCERTAINTY_STRIDE` | `100` |
| `E3_UNCERTAINTY_TOLERANCE` | `0.0001` |

These defaults are the values that previously shipped in `config.yml`, so behaviour is unchanged for existing
deployments. To reproduce a specific uncertainty run, pass an explicit `seed` on the uncertainty input — an absent seed
uses an unseeded generator and will not reproduce.

### Running with different settings

Locally, set them in the shell before starting E3:

```bash
E3_ENABLE_EDGES=false E3_UNCERTAINTY_MAX_ITERATIONS=5000 ./gradlew :web:bootRun
```

With `docker-compose`, add them under the `api_java` service:

```yaml
  api_java:
    environment:
      - E3_ENABLE_EDGES=false
      - E3_UNCERTAINTY_MAX_ITERATIONS=5000
```

## Technologies used
Python, Django, PostgreSQL, Docker
